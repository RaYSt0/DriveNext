package ru.student.drivenext.presentation

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SearchView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import ru.student.drivenext.R
import ru.student.drivenext.domain.Account
import ru.student.drivenext.domain.Car
import ru.student.drivenext.domain.CarSubmission
import ru.student.drivenext.domain.Transmission
import ru.student.drivenext.domain.Booking
import ru.student.drivenext.domain.RentalTerms

class DashboardScreen(
    private val activity: MainActivity,
    private val model: DashboardViewModel,
    private val pickAvatar: () -> Unit,
    private val pickCarPhotos: () -> Unit,
    private val takeCarPhoto: () -> Unit,
    private val logout: () -> Unit
) {
    private val prefs = activity.getSharedPreferences("drivenext_display", 0)
    private var dark = prefs.getBoolean("dark", false)
    private val ink get() = if (dark) 0xFFF9F5FF.toInt() else 0xFF23143F.toInt()
    private val muted get() = if (dark) 0xFFD4C8EB.toInt() else 0xFF625972.toInt()
    private val background get() = if (dark) 0xFF1E162D.toInt() else 0xFFFFFFFF.toInt()
    private val surface get() = if (dark) 0xFF302341.toInt() else 0xFFF4F0FF.toInt()
    private val accent get() = if (dark) 0xFFD1BBFF.toInt() else 0xFF5836BE.toInt()

    private val root = column()
    private val content = column()
    private var renderedPage: DashboardPage? = null
    private var heading: TextView? = null
    private var searchBack: View? = null
    private var search: SearchView? = null
    private var syncingQuery = false
    private var status: LinearLayout? = null
    private var accountBlock: LinearLayout? = null
    private var renderedAccount: Triple<Account?, Boolean, String?>? = null
    private var catalogStatus: Triple<Boolean, String?, Boolean>? = null
    private var adapter: CarAdapter? = null
    private var rentalSnapshot: List<Any?>? = null
    private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    init {
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(navigation(), LinearLayout.LayoutParams(-1, dp(64)))
    }

    private var submissionButton: Button? = null
    private var photoSection: LinearLayout? = null
    private var photoSnapshot: Triple<List<String>, Boolean, String?>? = null

    fun view(): View = root

    fun render(state: DashboardState) {
        if (renderedPage != state.page) {
            renderedPage = state.page
            renderedAccount = null
            catalogStatus = null
            heading = null
            search = null
            searchBack = null
            status = null
            accountBlock = null
            adapter = null
            rentalSnapshot = null
            submissionButton = null
            photoSection = null
            photoSnapshot = null
            content.removeAllViews()
            root.setBackgroundColor(background)
            root.removeViewAt(1)
            root.addView(navigation().apply {
                visibility = if (state.page in setOf(DashboardPage.RENTAL, DashboardPage.TRIP_SUCCESS,
                    DashboardPage.ADD_CAR, DashboardPage.CAR_ADDRESS, DashboardPage.CAR_INFO,
                    DashboardPage.CAR_PHOTOS, DashboardPage.CAR_SUCCESS)) View.GONE else View.VISIBLE
            }, LinearLayout.LayoutParams(-1, dp(64)))
            when (state.page) {
                DashboardPage.CATALOG -> catalog(state)
                DashboardPage.SETTINGS -> settings()
                DashboardPage.PROFILE -> profile()
                DashboardPage.FAVORITES -> favorites()
                DashboardPage.DETAILS, DashboardPage.RENTAL, DashboardPage.BOOKINGS,
                DashboardPage.BOOKING_DETAILS, DashboardPage.TRIP_SUCCESS -> Unit
                DashboardPage.ADD_CAR -> ownerIntro()
                DashboardPage.CAR_ADDRESS -> ownerAddress(state.submission)
                DashboardPage.CAR_INFO -> ownerDetails(state.submission)
                DashboardPage.CAR_PHOTOS -> ownerPhotos()
                DashboardPage.CAR_SUCCESS -> ownerSuccess()
            }
        }
        if (state.page == DashboardPage.CATALOG) {
            heading?.text = if (state.query.isBlank()) "Главная" else "Результаты поиска"
            searchBack?.visibility = if (state.query.isBlank()) View.GONE else View.VISIBLE
            search?.let { field ->
                if (field.query.toString() != state.query) {
                    syncingQuery = true
                    field.setQuery(state.query, false)
                    syncingQuery = false
                }
            }
            adapter?.submitList(state.cars)
            val snapshot = Triple(state.loadingCars, state.carError, state.cars.isEmpty())
            if (catalogStatus != snapshot) {
                catalogStatus = snapshot
                status?.apply {
                    removeAllViews()
                    when {
                        state.loadingCars -> addView(progress())
                        state.carError != null -> {
                            addView(label(state.carError, 16, muted))
                            addView(button("Повторить") { model.retryCatalog() })
                        }
                        state.cars.isEmpty() -> addView(label(
                            if (state.query.isBlank()) "Сейчас нет доступных автомобилей."
                            else "По этому запросу ничего не найдено.", 16, muted))
                    }
                }
            }
        }
        if (state.page == DashboardPage.FAVORITES) {
            adapter?.submitList(state.favorites)
            heading?.apply {
                text = state.favoritesError ?: if (state.favorites.isEmpty()) "Добавьте автомобиль через «Детали»." else ""
                visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        submissionButton?.isEnabled = when (state.page) {
            DashboardPage.CAR_ADDRESS -> state.submission.hasAddress
            DashboardPage.CAR_INFO -> state.submission.hasDetails
            else -> true
        }
        renderOwnerPhotos(state)
        renderRental(state)
        val accountSnapshot = Triple(state.account, state.loadingAccount, state.accountError)
        if (accountBlock != null && renderedAccount != accountSnapshot) {
            renderedAccount = accountSnapshot
            renderAccount(state)
        }
    }

    // SearchView передаёт запрос во ViewModel, RecyclerView показывает каталог и результаты.
    private fun catalog(state: DashboardState) {
        content.isFocusableInTouchMode = true
        val header = column().apply { setPadding(dp(20), dp(14), dp(20), dp(8)) }
        header.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            searchBack = label("‹", 29, accent, true).apply {
                contentDescription = "Вернуться к каталогу"
                gravity = Gravity.CENTER
                setOnClickListener { model.query("", immediate = true) }
            }.also { addView(it, LinearLayout.LayoutParams(dp(42), dp(48))) }
            heading = label("Главная", 26, bold = true).also { addView(it) }
        })
        search = SearchView(activity).apply {
            isIconifiedByDefault = false
            queryHint = "Марка или модель"
            setBackground(rounded(surface))
            findViewById<TextView>(resources.getIdentifier("search_src_text", "id", "android"))?.apply {
                setTextColor(ink)
                setHintTextColor(muted)
            }
            setQuery(state.query, false)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextChange(value: String): Boolean {
                    if (!syncingQuery) model.query(value)
                    return true
                }
                override fun onQueryTextSubmit(value: String): Boolean {
                    model.query(value, immediate = true)
                    clearFocus()
                    return true
                }
            })
        }.also { header.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) }
        content.addView(header)
        content.requestFocus()
        status = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }.also(content::addView)
        val cars = CarAdapter()
        adapter = cars
        content.addView(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = cars
            clipToPadding = false
            setPadding(dp(20), 0, dp(20), dp(12))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    // настройки открывают профиль, бронирования и другие разделы.
    private fun settings() {
        val section = scrollSection("Настройки", back = false)
        accountBlock = column().also(section::addView)
        section.addView(button("Мои бронирования") { model.show(DashboardPage.BOOKINGS) })
        section.addView(button("Тема · ${if (dark) "тёмная" else "светлая"}") {
            AlertDialog.Builder(activity).setTitle("Тема")
                .setSingleChoiceItems(arrayOf("Светлая", "Тёмная"), if (dark) 1 else 0) { dialog, index ->
                    dark = index == 1
                    prefs.edit().putBoolean("dark", dark).apply()
                    renderedPage = null
                    render(checkNotNull(model.state.value))
                    dialog.dismiss()
                }.show()
        })
        section.addView(button("Уведомления") {
            val systemSettings = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
            activity.startActivity(systemSettings)
        })
        section.addView(button("Подключить свой автомобиль") { model.show(DashboardPage.ADD_CAR) })
        section.addView(button("Помощь") {
            AlertDialog.Builder(activity).setTitle("Помощь")
                .setMessage("Найдите машину по марке или модели. Нажмите «Детали», чтобы посмотреть характеристики и цену.")
                .setPositiveButton("ОК", null).show()
        })
        section.addView(button("Пригласи друга") {
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Посмотри DriveNext: https://github.com/RaYSt0/DriveNext")
            }, "Пригласи друга"))
        })
    }

    // профиль позволяет сменить аватар или выйти из аккаунта.
    private fun profile() {
        val section = scrollSection("Профиль")
        accountBlock = column().also(section::addView)
        section.addView(button("Выйти из профиля", primary = true, action = logout))
    }

    private fun renderAccount(state: DashboardState) {
        val block = accountBlock ?: return
        val profile = state.page == DashboardPage.PROFILE
        val account = state.account
        block.removeAllViews()
        val card = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val avatar = ImageView(activity).apply {
            contentDescription = if (profile) "Сменить аватар" else "Аватар пользователя"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(this@DashboardScreen.background)
            clipToOutline = true
            val bitmap = account?.avatar
            if (bitmap == null) setImageResource(R.drawable.ic_splash) else setImageBitmap(bitmap)
            if (profile) setOnClickListener { if (!state.loadingAccount) pickAvatar() }
        }
        card.addView(avatar, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(12) })
        card.addView(column().apply {
            addView(label(account?.name ?: "Профиль пользователя", 17, bold = true))
            addView(label(account?.email.orEmpty(), 14, muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (!profile) card.setOnClickListener { model.show(DashboardPage.PROFILE) }
        block.addView(card)
        if (profile) block.addView(button("Сменить аватар", action = pickAvatar).apply { isEnabled = !state.loadingAccount })
        if (state.loadingAccount) block.addView(progress())
        state.accountError?.let {
            block.addView(label(it, 15, muted))
            block.addView(button("Обновить профиль") { model.loadAccount() })
        }
    }

    private fun ownerIntro() {
        val section = scrollSection("Стать арендодателем")
        section.addView(label("Добавьте свой автомобиль в DriveNext", 18, bold = true))
        section.addView(ownerInfo("Как это работает", "Укажите адрес, характеристики автомобиля и приложите фотографии."))
        section.addView(ownerInfo("Фотографии", "Снимите автомобиль с нескольких сторон при хорошем освещении."))
        section.addView(button("Начать", primary = true, action = model::advanceCarSubmission))
    }

    private fun ownerInfo(title: String, description: String) = column().apply {
        background = rounded(surface)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        addView(label(title, 17, bold = true))
        addView(label(description, 15, muted))
    }

    private fun ownerAddress(draft: CarSubmission) {
        val section = scrollSection("Добавление автомобиля")
        section.addView(label("Где расположен автомобиль?", 17, bold = true))
        section.ownerInput("Город, улица, дом", draft.address, 300) { value ->
            model.updateSubmission { it.copy(address = value) }
        }
        submissionButton = button("Далее", primary = true, action = model::advanceCarSubmission).also(section::addView)
    }

    private fun ownerDetails(draft: CarSubmission) {
        val section = scrollSection("Данные автомобиля")
        section.ownerInput("Год выпуска", draft.year, 4, numeric = true) { value ->
            model.updateSubmission { it.copy(year = value) }
        }
        section.ownerInput("Марка", draft.make, 80) { value ->
            model.updateSubmission { it.copy(make = value) }
        }
        section.ownerInput("Модель", draft.model, 80) { value ->
            model.updateSubmission { it.copy(model = value) }
        }
        val choices = Transmission.entries
        val names = listOf("Выберите трансмиссию") + choices.map { it.label }
        section.addView(label("Тип трансмиссии", 15, muted))
        section.addView(Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, names).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            minimumHeight = dp(48)
            setSelection(draft.transmission?.let { choices.indexOf(it) + 1 } ?: 0)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                    (view as? TextView)?.setTextColor(ink)
                    model.updateSubmission { it.copy(transmission = choices.getOrNull(position - 1)) }
                }

                override fun onNothingSelected(parent: AdapterView<*>) = Unit
            }
        })
        section.ownerInput("Пробег, км", draft.mileage, 9, numeric = true) { value ->
            model.updateSubmission { it.copy(mileage = value) }
        }
        section.ownerInput("Описание", draft.description, 2000, multiline = true) { value ->
            model.updateSubmission { it.copy(description = value) }
        }
        submissionButton = button("Отправить", primary = true, action = model::advanceCarSubmission).also(section::addView)
    }

    private fun LinearLayout.ownerInput(
        title: String, value: String, limit: Int, numeric: Boolean = false,
        multiline: Boolean = false, change: (String) -> Unit
    ) {
        addView(label(title, 15, muted))
        addView(input(title, value, if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT).apply {
            filters = arrayOf(InputFilter.LengthFilter(limit))
            if (multiline) {
                setSingleLine(false)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                gravity = Gravity.TOP
            }
            setText(value)
            doAfterTextChanged { change(it.toString()) }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun ownerPhotos() {
        val section = scrollSection("Фотографии автомобиля")
        photoSection = column().also(section::addView)
    }

    private fun renderOwnerPhotos(state: DashboardState) {
        val section = photoSection ?: return
        val photos = state.submission.photos
        val busy = state.submittingCar
        val snapshot = Triple(photos, busy, state.submissionMessage)
        if (photoSnapshot == snapshot) return
        photoSnapshot = snapshot
        section.removeAllViews()
        section.addView(label("Фотографии · ${photos.size} из ${CarSubmission.MAX_PHOTOS}", 16, muted))
        for (pair in photos.chunked(2)) {
            val row = LinearLayout(activity)
            pair.forEach { uri ->
                val item = column().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
                val thumbnail = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(surface)
                    clipToOutline = true
                    contentDescription = "Фотография автомобиля ${photos.indexOf(uri) + 1}"
                }
                item.addView(thumbnail, LinearLayout.LayoutParams(-1, dp(115)))
                activity.lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        runCatching {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.contentResolver, Uri.parse(uri))) { decoder, info, _ ->
                                decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 300))
                            }
                        }.getOrNull()
                    }
                    if (bitmap != null) thumbnail.setImageBitmap(bitmap)
                }
                item.addView(button("Удалить") {
                    model.updateSubmission { it.copy(photos = it.photos - uri) }
                }.apply { isEnabled = !busy })
                row.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
            }
            if (pair.size == 1) row.addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
            section.addView(row)
        }
        val canAdd = !busy && photos.size < CarSubmission.MAX_PHOTOS
        section.addView(button("Выбрать из галереи", action = pickCarPhotos).apply { isEnabled = canAdd })
        section.addView(button("Сделать фото", action = takeCarPhoto).apply { isEnabled = canAdd })
        section.addView(button("Далее", primary = true, action = model::advanceCarSubmission).apply {
            isEnabled = photos.isNotEmpty() && !busy
        })
        if (busy) {
            section.addView(progress())
            section.addView(label("Отправляем автомобиль и фотографии…", 15, muted))
        }
        state.submissionMessage?.let { section.addView(label(it, 15, muted)) }
    }

    private fun ownerSuccess() {
        val section = scrollSection("Ваш автомобиль добавлен", back = false)
        section.addView(label("✓ Заявка одобрена", 23, accent, true))
        section.addView(button("На главную", primary = true) { model.show(DashboardPage.CATALOG) })
    }

    private fun renderRental(state: DashboardState) {
        val booking = state.bookings.firstOrNull { it.id == state.selectedBookingId }
        val snapshot = when (state.page) {
            DashboardPage.DETAILS -> listOf(state.selectedCar, state.loadingDetails, state.detailError,
                state.favorites.any { it.id == state.selectedCar?.id }, state.rentalBusy, state.rentalError)
            DashboardPage.RENTAL -> listOf(state.selectedCar, state.draft.start, state.draft.end,
                state.rentalBusy, state.rentalError, state.account?.license, state.account?.driverName)
            DashboardPage.BOOKINGS -> listOf(state.bookings, state.bookingsError)
            DashboardPage.BOOKING_DETAILS -> listOf(booking, state.rentalBusy, state.rentalError)
            DashboardPage.TRIP_SUCCESS -> emptyList()
            else -> return
        }
        if (rentalSnapshot == snapshot) return
        rentalSnapshot = snapshot
        content.removeAllViews()
        when (state.page) {
            DashboardPage.DETAILS -> details(state)
            DashboardPage.RENTAL -> rentalForm(state)
            DashboardPage.BOOKINGS -> bookings(state)
            DashboardPage.BOOKING_DETAILS -> bookingDetails(state, booking)
            DashboardPage.TRIP_SUCCESS -> scrollSection("Удачной поездки!", back = false).apply {
                addView(label("Бронирование успешно создано.", 18, muted))
                addView(button("Перейти к своим бронированиям", primary = true) { model.show(DashboardPage.BOOKINGS) })
                addView(button("Домой") { model.show(DashboardPage.CATALOG) })
            }
            else -> Unit
        }
    }

    // избранное использует те же карточки, что и каталог.
    private fun favorites() {
        content.addView(label("Избранное", 27, bold = true).apply {
            setPadding(dp(20), dp(14), dp(20), dp(8))
        })
        heading = label("", 16, muted).apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
            .also(content::addView)
        val cars = CarAdapter()
        adapter = cars
        content.addView(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = cars
            clipToPadding = false
            setPadding(dp(20), 0, dp(20), dp(12))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    // детали показывают данные машины, состояние сердца и переход к аренде.
    private fun details(state: DashboardState) {
        val section = scrollSection("Детали")
        val car = state.selectedCar ?: return
        section.carSummary(car)
        if (state.loadingDetails) section.addView(progress())
        state.detailError?.let {
            section.addView(label(it, 15, muted))
            section.addView(button("Повторить") { model.retryDetails() })
        }
        val favorite = state.favorites.any { it.id == car.id }
        section.addView(button(if (favorite) "♥  В избранном" else "♡  В избранное", primary = favorite) {
            model.toggleFavorite()
        }.apply { isEnabled = !state.rentalBusy })
        section.addView(button("Забронировать", primary = true) {
            model.show(DashboardPage.RENTAL, car)
        }.apply { isEnabled = !state.rentalBusy })
        state.rentalError?.let { section.addView(label(it, 15, muted)) }
    }

    // форма принимает даты и данные водителя, показывает расчёт и отправляет заявку.
    private fun rentalForm(state: DashboardState) {
        val section = scrollSection("Оформление аренды")
        val car = state.selectedCar ?: return
        val draft = state.draft
        section.carSummary(car)
        section.addView(button("Начало · ${dateFormat.format(draft.start)}, 10:00 МСК") {
            pickDate(draft.start, LocalDate.now(RentalTerms.zone)) { model.updateRentalDate(true, it) }
        }.apply { isEnabled = !state.rentalBusy })
        section.addView(button("Окончание · ${dateFormat.format(draft.end)}, 10:00 МСК") {
            pickDate(draft.end, draft.start.plusDays(1)) { model.updateRentalDate(false, it) }
        }.apply { isEnabled = !state.rentalBusy })
        val driver = input("ФИО водителя", draft.driver, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val license = input("Номер водительского удостоверения", draft.license, InputType.TYPE_CLASS_NUMBER)
        license.filters = arrayOf(InputFilter.LengthFilter(10))
        section.addView(driver)
        section.addView(license)
        driver.isEnabled = !state.rentalBusy
        license.isEnabled = !state.rentalBusy
        driver.doAfterTextChanged { model.updateDriver(it.toString(), license.text.toString()) }
        license.doAfterTextChanged { model.updateDriver(driver.text.toString(), it.toString()) }
        section.costs(draft.days * car.price, draft.days * RentalTerms.insuranceDaily, RentalTerms.deposit)
        state.rentalError?.let { section.addView(label(it, 15, muted)) }
        if (state.rentalBusy) section.addView(progress())
        section.addView(button("Продолжить", primary = true, action = model::confirmRental)
            .apply { isEnabled = !state.rentalBusy })
    }

    private fun input(hintText: String, value: String, type: Int) = EditText(activity).apply {
        hint = hintText
        contentDescription = hintText
        inputType = type
        setSingleLine()
        setTextColor(ink)
        setHintTextColor(muted)
        setText(value)
    }

    private fun pickDate(selected: LocalDate, minimum: LocalDate, onSelect: (LocalDate) -> Unit) {
        DatePickerDialog(activity, { _, year, month, day -> onSelect(LocalDate.of(year, month + 1, day)) },
            selected.year, selected.monthValue - 1, selected.dayOfMonth).apply {
            datePicker.minDate = minimum.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.show()
    }

    // действующие заявки открываются для просмотра, остальные попадают в историю.
    private fun bookings(state: DashboardState) {
        val section = scrollSection("Мои бронирования")
        state.bookingsError?.let { section.addView(label(it, 16, muted)) }
        val now = System.currentTimeMillis()
        val (active, history) = state.bookings.partition { it.isActive(now) }
        section.addView(label("Активные", 19, bold = true))
        if (active.isEmpty()) section.addView(label("Активных бронирований нет.", 15, muted))
        active.sortedBy { it.draft.start }.forEach { booking ->
            section.addView(button("${booking.car.title}\nНачало · ${dateFormat.format(booking.draft.start)}, 10:00 МСК") {
                model.openBooking(booking)
            })
        }
        section.addView(label("История", 19, bold = true).apply { setPadding(0, dp(12), 0, dp(6)) })
        if (history.isEmpty()) section.addView(label("История пока пуста.", 15, muted))
        history.forEach { booking ->
            val status = if (booking.cancelled) "Отменено · период до" else "Завершено"
            section.addView(label("${booking.car.title}\n$status ${dateFormat.format(booking.draft.end)}", 16, muted)
                .apply { setPadding(0, 0, 0, dp(12)) })
        }
    }

    // здесь видны данные заявки и кнопка отмены для активной аренды.
    private fun bookingDetails(state: DashboardState, booking: Booking?) {
        val section = scrollSection("Детали бронирования")
        if (booking == null) {
            section.addView(label("Бронирование не найдено.", 16, muted))
            return
        }
        val active = booking.isActive(System.currentTimeMillis())
        val status = when {
            booking.cancelled -> "Отменено"
            active -> "Одобрено"
            else -> "Завершено"
        }
        section.addView(label("№ ${booking.id}  ·  $status", 17, accent, true))
        section.carSummary(booking.car)
        section.addView(label("${dateFormat.format(booking.draft.start)} — ${dateFormat.format(booking.draft.end)} · 10:00 МСК", 16))
        section.addView(label("Водитель · ${booking.draft.driver}", 16))
        section.addView(label("Удостоверение · ${booking.draft.license}", 16))
        section.costs(booking.rentalCost, booking.insuranceCost, booking.deposit)
        state.rentalError?.let { section.addView(label(it, 15, muted)) }
        if (active) section.addView(button("Отменить бронирование") {
            AlertDialog.Builder(activity).setTitle("Отменить бронирование?")
                .setNegativeButton("Назад", null)
                .setPositiveButton("Отменить") { _, _ -> model.cancelBooking() }.show()
        }.apply { isEnabled = !state.rentalBusy })
    }

    private fun LinearLayout.carSummary(car: Car) {
        addView(label(car.title, 24, bold = true))
        addView(label(car.characteristics, 16, muted))
        addView(label(car.rate, 20, accent, true))
        addView(label(car.address, 15, muted))
    }

    private fun LinearLayout.costs(rental: Long, insurance: Long, deposit: Long) {
        addView(label("Аренда за весь период · $rental ₽", 16).apply { setPadding(0, dp(12), 0, 0) })
        addView(label("Страховка · $insurance ₽", 16))
        addView(label("Итого · ${rental + insurance} ₽", 20, accent, true))
        addView(label("Возвращаемый депозит · $deposit ₽", 15, muted))
    }

    // нижняя панель переключает разделы и выделяет активную вкладку.
    private fun navigation() = LinearLayout(activity).apply {
        setBackgroundColor(surface)
        val page = renderedPage
        val tabs = listOf(
            Triple("⌂", "Главная", DashboardPage.CATALOG),
            Triple("♡", "Избранное", DashboardPage.FAVORITES),
            Triple("⚙", "Настройки", DashboardPage.SETTINGS)
        )
        for ((icon, title, target) in tabs) {
            val selected = when (page) {
                DashboardPage.FAVORITES -> target == page
                DashboardPage.BOOKINGS, DashboardPage.BOOKING_DETAILS -> target == DashboardPage.SETTINGS
                DashboardPage.SETTINGS, DashboardPage.PROFILE, DashboardPage.ADD_CAR -> target == DashboardPage.SETTINGS
                else -> target == DashboardPage.CATALOG
            }
            addView(label("$icon\n$title", 14, if (selected) accent else muted, selected).apply {
                gravity = Gravity.CENTER
                isSelected = selected
                setOnClickListener {
                    if (target == DashboardPage.CATALOG && page == target) model.query("", immediate = true)
                    else model.show(target)
                }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun scrollSection(title: String, back: Boolean = true): LinearLayout {
        val section = column().apply { setPadding(dp(20), dp(12), dp(20), dp(20)) }
        content.addView(ScrollView(activity).apply { addView(section) }, LinearLayout.LayoutParams(-1, -1))
        if (back) section.addView(button("‹ Назад") { model.back() })
        section.addView(label(title, 27, bold = true).apply { setPadding(0, dp(8), 0, dp(16)) })
        return section
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun label(value: String, size: Int, color: Int = ink, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(title: String, primary: Boolean = false, action: () -> Unit) =
        Button(activity).apply {
            text = title
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(if (primary) Color.WHITE else ink)
            backgroundTintList = ColorStateList.valueOf(if (primary) 0xFF5935BE.toInt() else surface)
            setOnClickListener { action() }
        }

    private fun progress() = ProgressBar(activity).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { gravity = Gravity.CENTER }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    // адаптер связывает автомобили с карточками, DiffUtil сравнивает ID и содержимое.
    private inner class CarAdapter : ListAdapter<Car, CarHolder>(object : DiffUtil.ItemCallback<Car>() {
        override fun areItemsTheSame(old: Car, new: Car) = old.id == new.id
        override fun areContentsTheSame(old: Car, new: Car) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CarHolder()
        override fun onBindViewHolder(holder: CarHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class CarHolder : RecyclerView.ViewHolder(column()) {
        private val title = label("", 21, bold = true)
        private val info = label("", 15, muted)
        private val price = label("", 18, accent, true)
        private var car: Car? = null

        init {
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { topMargin = dp(12) }
                setPadding(dp(16), dp(14), dp(16), dp(10))
                background = rounded(surface)
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(column().apply {
                        addView(title)
                        addView(info)
                        addView(price)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ImageView(activity).apply {
                        setImageResource(R.drawable.ic_splash)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(76), dp(76)))
                })
                addView(LinearLayout(activity).apply {
                    addView(button("Детали") { car?.let { model.show(DashboardPage.DETAILS, it) } },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    addView(button("Забронировать", primary = true) { car?.let { model.show(DashboardPage.RENTAL, it) } },
                        LinearLayout.LayoutParams(0, -2, 1.5f))
                })
            }
        }

        fun bind(item: Car) {
            car = item
            title.text = item.title
            info.text = item.characteristics
            price.text = item.rate
        }
    }
}
