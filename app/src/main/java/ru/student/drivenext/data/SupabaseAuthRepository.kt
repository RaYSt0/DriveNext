package ru.student.drivenext.data

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import ru.student.drivenext.BuildConfig
import ru.student.drivenext.domain.Account
import ru.student.drivenext.domain.Car
import ru.student.drivenext.domain.CarSubmission
import ru.student.drivenext.domain.DashboardRepository
import ru.student.drivenext.domain.AuthOutcome
import ru.student.drivenext.domain.AuthRepository
import ru.student.drivenext.domain.RegistrationData
import ru.student.drivenext.domain.SessionRepository
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class SupabaseAuthRepository(
    private val context: Context,
    private val session: SessionRepository
) : AuthRepository, DashboardRepository {
    private val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    private val oauthPreferences = context.getSharedPreferences("drivenext_oauth", Context.MODE_PRIVATE)

    // функция search_cars возвращает каталог или результаты поиска порциями.
    override suspend fun cars(query: String): List<Car> = withContext(Dispatchers.IO) {
        val token = activeToken()
        val body = JSONObject().put("query", query).toString().toByteArray()
        val cars = mutableListOf<Car>()
        do {
            val page = JSONArray(requestBytes("POST", "/rest/v1/rpc/search_cars?order=id.asc&limit=100&offset=${cars.size}",
                body, "application/json", token).decodeToString())
            for (i in 0 until page.length()) {
                cars += parseCar(page.getJSONObject(i))
            }
        } while (page.length() == 100)
        cars
    }

    // загружаем свежие данные одного автомобиля по ID.
    override suspend fun car(id: Long): Car = withContext(Dispatchers.IO) {
        val response = requestBytes("GET", "/rest/v1/cars?id=eq.$id&select=*&limit=1",
            null, "application/json", activeToken()).decodeToString()
        parseCar(JSONArray(response).getJSONObject(0))
    }

    private fun parseCar(row: JSONObject) = Car(row.getLong("id"), row.getString("make"),
        row.getString("model"), row.getInt("price_per_day"), row.getString("transmission"),
        row.getString("fuel"), row.getInt("seats"),
        row.optString("address", ru.student.drivenext.domain.RentalTerms.demoAddress))

    // Профиль собирается из Supabase Auth и таблицы profiles.
    override suspend fun account(): Account = withContext(Dispatchers.IO) {
        val token = activeToken()
        val user = request("GET", "/auth/v1/user", token = token)
        val meta = user.optJSONObject("user_metadata") ?: JSONObject()
        val userId = user.getString("id")
        val response = requestBytes("GET",
            "/rest/v1/profiles?id=eq.$userId&select=first_name,surname,patronymic,license_number,avatar_path",
            null, "application/json", token).decodeToString()
        val profile = JSONArray(response).optJSONObject(0) ?: JSONObject()
        val email = user.optString("email")
        val name = listOf(profile.optString("first_name"), profile.optString("surname"))
            .filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { meta.optString("full_name") }
            .ifBlank { email.substringBefore('@') }
            .ifBlank { "Пользователь DriveNext" }
        val path = meta.optString("drivenext_avatar").ifBlank {
            if (profile.isNull("avatar_path")) "" else profile.optString("avatar_path")
        }
        val avatar = if (path.startsWith("$userId/")) {
            try {
                val bytes = requestBytes("GET",
                    "/storage/v1/object/authenticated/identity-documents/${Uri.encode(path, "/")}",
                    null, "application/json", token)
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = maxOf(1, maxOf(options.outWidth, options.outHeight) / 256)
                options.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: SupabaseRequestException) {
                null
            }
        } else null
        val driverName = listOf("surname", "first_name", "patronymic")
            .map { if (profile.isNull(it)) "" else profile.optString(it) }
            .filter { it.isNotBlank() }.joinToString(" ").ifBlank { meta.optString("full_name") }
        Account(name, email, avatar, driverName, profile.optString("license_number"))
    }

    // Загружаем фото в закрытое хранилище и сохраняем путь в метаданных аккаунта.
    override suspend fun replaceAvatar(uri: String): Unit = withContext(Dispatchers.IO) {
        val token = activeToken()
        val id = checkNotNull(session.userId())
        val path = upload(id, "avatar", uri, token)
        request("PUT", "/auth/v1/user",
            JSONObject().put("data", JSONObject().put("drivenext_avatar", path)), token)
    }

    private fun submissionExists(id: String, token: String): Boolean {
        val existing = requestBytes("GET", "/rest/v1/car_submissions?id=eq.$id&select=id&limit=1",
            null, "application/json", token).decodeToString()
        return JSONArray(existing).length() > 0
    }

    // Снимки загружаются до отправки анкеты. Повторная попытка использует тот же ID.
    override suspend fun submitCar(submission: CarSubmission): Unit = withContext(Dispatchers.IO) {
        require(submission.hasAddress && submission.hasDetails && submission.photos.size in 1..CarSubmission.MAX_PHOTOS)
        val token = activeToken()
        val userId = checkNotNull(session.userId())
        if (submissionExists(submission.id, token)) return@withContext

        val paths = submission.photos.mapIndexed { index, photo ->
            val path = "$userId/${submission.id}/${index + 1}.jpg"
            val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(photo))
            val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val scale = minOf(1.0, 1600.0 / maxOf(width, height))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()))
            }
            val bytes = try {
                ByteArrayOutputStream().use { output ->
                    check(image.compress(Bitmap.CompressFormat.JPEG, 85, output))
                    output.toByteArray()
                }
            } finally {
                image.recycle()
            }
            requestBytes("POST", "/storage/v1/object/car-submission-photos/$path", bytes,
                "image/jpeg", token, mapOf("x-upsert" to "true"))
            path
        }

        val body = JSONObject()
            .put("id", submission.id)
            .put("address", submission.address.trim())
            .put("production_year", submission.year.toInt())
            .put("make", submission.make.trim())
            .put("model", submission.model.trim())
            .put("transmission", requireNotNull(submission.transmission).name)
            .put("mileage", submission.mileage.toInt())
            .put("description", submission.description.trim())
            .put("photo_paths", JSONArray(paths))
        requestBytes("POST", "/rest/v1/car_submissions?on_conflict=id",
            body.toString().encodeToByteArray(), "application/json", token,
            mapOf("Prefer" to "resolution=ignore-duplicates,return=minimal"))
    }

    private suspend fun activeToken(): String {
        if (!session.hasValidAccessToken()) check(refreshSession()) { "Войдите в аккаунт снова." }
        return checkNotNull(session.accessToken())
    }

    override suspend fun signIn(email: String, password: String): AuthOutcome = withContext(Dispatchers.IO) {
        val response = try {
            request(
                "POST", "/auth/v1/token?grant_type=password",
                JSONObject().put("email", email).put("password", password)
            )
        } catch (error: SupabaseRequestException) {
            when {
                error.message.contains("Invalid login credentials", ignoreCase = true) ->
                    throw IllegalArgumentException("Неверный email или пароль.")
                error.message.contains("Email not confirmed", ignoreCase = true) ->
                    throw IllegalStateException("Подтвердите адрес электронной почты, затем войдите.")
                else -> throw error
            }
        }
        saveSession(response)
        AuthOutcome.SIGNED_IN
    }

    override suspend fun register(data: RegistrationData): AuthOutcome = withContext(Dispatchers.IO) {
        verifyRegistrationBackend()
        val metadata = JSONObject()
            .put("surname", data.surname.trim())
            .put("first_name", data.name.trim())
            .put("patronymic", data.patronymic.trim())
        val signup = request(
            "POST", "/auth/v1/signup",
            JSONObject().put("email", data.email.trim()).put("password", data.password)
                .put("data", metadata)
        )
        if (signup.optString("access_token").isBlank()) {
            return@withContext AuthOutcome.EMAIL_CONFIRMATION_REQUIRED
        }
        saveSession(signup)
        val userId = session.userId() ?: error("Не удалось получить ID пользователя.")
        val accessToken = session.accessToken() ?: error("Не удалось получить токен доступа.")
        val avatarPath = data.avatarUri?.let { upload(userId, "avatar", it, accessToken) }
        val licensePath = upload(userId, "license", requireNotNull(data.licenseUri), accessToken)
        val passportPath = upload(userId, "passport", requireNotNull(data.passportUri), accessToken)
        val profile = JSONObject()
            .put("id", userId)
            .put("surname", data.surname.trim())
            .put("first_name", data.name.trim())
            .put("patronymic", data.patronymic.trim().ifBlank { JSONObject.NULL })
            .put("birth_date", LocalDate.parse(data.birthDate, DateTimeFormatter.ofPattern("MM/dd/uuuu")).toString())
            .put("gender", data.gender)
            .put("license_number", data.licenseNumber.trim())
            .put("issue_date", LocalDate.parse(data.issueDate, DateTimeFormatter.ofPattern("dd/MM/uuuu")).toString())
            .put("avatar_path", avatarPath ?: JSONObject.NULL)
            .put("license_photo_path", licensePath)
            .put("passport_photo_path", passportPath)
        request("POST", "/rest/v1/profiles?on_conflict=id", profile, accessToken, mapOf("Prefer" to "resolution=merge-duplicates"))
        AuthOutcome.SIGNED_IN
    }

    override suspend fun refreshSession(): Boolean = withContext(Dispatchers.IO) {
        val refreshToken = session.refreshToken() ?: return@withContext false
        try {
            saveSession(request(
                "POST", "/auth/v1/token?grant_type=refresh_token",
                JSONObject().put("refresh_token", refreshToken)
            ))
            true
        } catch (error: SupabaseRequestException) {
            if (error.code in 400..499) session.clear()
            false
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun googleSignInUrl(): String = withContext(Dispatchers.IO) {
        requireConfigured()
        val settings = request("GET", "/auth/v1/settings")
        check(settings.optJSONObject("external")?.optBoolean("google") == true) {
            "Вход через Google не включён в настройках Supabase."
        }
        oauthPreferences.edit().putLong("pending_at", System.currentTimeMillis()).apply()
        Uri.parse("$baseUrl/auth/v1/authorize").buildUpon()
            .appendQueryParameter("provider", "google")
            .appendQueryParameter("redirect_to", "drivenext://auth-callback")
            .build().toString()
    }

    override suspend fun acceptGoogleCallback(uri: String): Boolean = withContext(Dispatchers.IO) {
        val callback = Uri.parse(uri)
        val startedAt = oauthPreferences.getLong("pending_at", 0L)
        oauthPreferences.edit().remove("pending_at").apply()
        if (callback.scheme != "drivenext" || callback.host != "auth-callback" ||
            startedAt == 0L || System.currentTimeMillis() - startedAt > 5 * 60 * 1000L) return@withContext false
        val params = Uri.parse("https://callback.invalid/?${callback.fragment.orEmpty()}")
        val error = params.getQueryParameter("error_description")
            ?: callback.getQueryParameter("error_description")
        if (error != null) throw IllegalStateException(error)
        val accessToken = params.getQueryParameter("access_token") ?: return@withContext false
        val refreshToken = params.getQueryParameter("refresh_token") ?: return@withContext false
        val expiresIn = params.getQueryParameter("expires_in")?.toLongOrNull() ?: 3600L
        val user = request("GET", "/auth/v1/user", null, accessToken)
        val userId = user.optString("id").takeIf { it.isNotBlank() } ?: return@withContext false
        session.save(accessToken, refreshToken, userId, expiresIn)
        true
    }

    private fun saveSession(response: JSONObject) {
        val accessToken = response.optString("access_token").takeIf { it.isNotBlank() }
            ?: error("Сервер не вернул токен доступа.")
        val refreshToken = response.optString("refresh_token").takeIf { it.isNotBlank() }
            ?: error("Сервер не вернул токен обновления.")
        val userId = response.optJSONObject("user")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: error("Сервер не вернул ID пользователя.")
        session.save(accessToken, refreshToken, userId, response.optLong("expires_in", 3600L))
    }

    private fun verifyRegistrationBackend() {
        val missing = mutableListOf<String>()
        try {
            requestBytes("GET", "/rest/v1/profiles?select=id&limit=1", null,
                "application/json", null, emptyMap())
        } catch (error: SupabaseRequestException) {
            if (error.code == 404) missing += "таблица profiles"
            else if (error.code !in listOf(401, 403)) throw error
        }
        val settings = request("GET", "/auth/v1/settings")
        if (!settings.optBoolean("mailer_autoconfirm")) missing += "подтверждение email включено"
        if (missing.isNotEmpty()) {
            error("Сервер регистрации ещё не настроен: ${missing.joinToString()}. Выполните настройку Supabase из README.")
        }
    }

    private fun upload(userId: String, name: String, uriString: String, token: String): String {
        val uri = Uri.parse(uriString)
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("Не удалось открыть выбранное фото.")
        val bytes = stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 10 * 1024 * 1024) error("Размер фото не должен превышать 10 МБ.")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
        val extension = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
        val path = "$userId/$name.$extension"
        requestBytes("POST", "/storage/v1/object/identity-documents/$path", bytes, mime, token,
            mapOf("x-upsert" to "true"))
        return path
    }

    private fun request(
        method: String, path: String, body: JSONObject? = null,
        token: String? = null, headers: Map<String, String> = emptyMap()
    ): JSONObject {
        val response = requestBytes(method, path, body?.toString()?.toByteArray(Charsets.UTF_8),
            "application/json", token, headers).decodeToString()
        return if (response.isBlank()) JSONObject() else JSONObject(response)
    }

    private fun requestBytes(
        method: String, path: String, body: ByteArray?, mime: String,
        token: String?, headers: Map<String, String> = emptyMap()
    ): ByteArray {
        requireConfigured()
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("apikey", key)
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", mime)
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val bytes = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes() } ?: byteArrayOf()
            if (code !in 200..299) {
                val message = runCatching {
                    val json = JSONObject(bytes.decodeToString())
                    json.optString("msg").ifBlank {
                        json.optString("message").ifBlank { json.optString("error_description") }
                    }
                }.getOrNull().orEmpty().ifBlank { "Ошибка сервера ($code)." }
                throw SupabaseRequestException(code, message)
            }
            return bytes
        } finally {
            connection.disconnect()
        }
    }

    private fun requireConfigured() {
        check(baseUrl.startsWith("https://") && key.isNotBlank()) {
            "Укажите URL проекта и Publishable key Supabase в local.properties."
        }
    }
}

class SupabaseRequestException(val code: Int, override val message: String) : Exception(message)
