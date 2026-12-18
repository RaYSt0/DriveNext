package ru.student.drivenext.presentation

import android.content.SharedPreferences
import java.time.LocalDate
import kotlinx.coroutines.flow.catch
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.student.drivenext.domain.Account
import ru.student.drivenext.domain.Car
import ru.student.drivenext.domain.CarSubmission
import ru.student.drivenext.domain.Booking
import ru.student.drivenext.domain.RentalDraft
import ru.student.drivenext.domain.RentalRepository
import ru.student.drivenext.domain.DashboardRepository
import ru.student.drivenext.domain.SessionRepository

enum class DashboardPage { CATALOG, SETTINGS, PROFILE, BOOKINGS, ADD_CAR, CAR_ADDRESS, CAR_INFO, CAR_PHOTOS, CAR_SUCCESS, DETAILS, RENTAL, FAVORITES, TRIP_SUCCESS, BOOKING_DETAILS }

data class DashboardState(
    val page: DashboardPage = DashboardPage.CATALOG,
    val query: String = "",
    val cars: List<Car> = emptyList(),
    val loadingCars: Boolean = false,
    val carError: String? = null,
    val account: Account? = null,
    val loadingAccount: Boolean = false,
    val accountError: String? = null,
    val selectedCar: Car? = null,
    val loadingDetails: Boolean = false,
    val detailError: String? = null,
    val favorites: List<Car> = emptyList(),
    val bookings: List<Booking> = emptyList(),
    val selectedBookingId: Long? = null,
    val draft: RentalDraft = RentalDraft(),
    val rentalBusy: Boolean = false,
    val rentalError: String? = null,
    val favoritesError: String? = null,
    val bookingsError: String? = null,
    val submission: CarSubmission = CarSubmission(),
    val submittingCar: Boolean = false,
    val submissionMessage: String? = null
)

class DashboardViewModel(
    private val repository: DashboardRepository,
    private val session: SessionRepository,
    private val preferences: SharedPreferences,
    private val rentals: RentalRepository
) : ViewModel() {
    private val mutableState = MutableLiveData(DashboardState())
    val state: LiveData<DashboardState> = mutableState
    private val current get() = checkNotNull(mutableState.value)
    private var userId: String? = null
    private var catalogJob: Job? = null
    private var accountJob: Job? = null
    private var detailJob: Job? = null
    private var favoriteJob: Job? = null
    private var bookingJob: Job? = null
    private var mutationJob: Job? = null
    private var submissionJob: Job? = null
    private var carOrigin = DashboardPage.CATALOG
    private var rentalFromDetails = false
    private var bookingsOrigin = DashboardPage.SETTINGS

    // После входа подписываемся на данные Room этого аккаунта и восстанавливаем поисковый запрос.
    fun open() {
        val id = session.userId() ?: return
        if (id == userId) return
        reset()
        userId = id
        favoriteJob = viewModelScope.launch {
            rentals.favorites(id).catch {
                mutableState.value = current.copy(favoritesError = "Не удалось загрузить избранное.")
            }.collect { mutableState.value = current.copy(favorites = it, favoritesError = null) }
        }
        bookingJob = viewModelScope.launch {
            rentals.bookings(id).catch {
                mutableState.value = current.copy(bookingsError = "Не удалось загрузить бронирования.")
            }.collect { mutableState.value = current.copy(bookings = it, bookingsError = null) }
        }
        query(preferences.getString("query_$id", "").orEmpty(), immediate = true)
    }

    fun reset() {
        userId = null
        catalogJob?.cancel()
        accountJob?.cancel()
        detailJob?.cancel()
        favoriteJob?.cancel()
        bookingJob?.cancel()
        mutationJob?.cancel()
        submissionJob?.cancel()
        mutableState.value = DashboardState()
    }

    // сохраняем запрос, отменяем предыдущий поиск и ждём 350 мс после ввода.
    fun query(text: String, immediate: Boolean = false) {
        val id = userId ?: return
        val term = text.trim()
        preferences.edit().putString("query_$id", term).apply()
        catalogJob?.cancel()
        mutableState.value = current.copy(query = text, cars = emptyList(), loadingCars = true, carError = null)
        catalogJob = viewModelScope.launch {
            if (!immediate && term.isNotEmpty()) delay(350)
            try {
                val cars = repository.cars(term)
                mutableState.value = current.copy(cars = cars, loadingCars = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val error = if (term.isEmpty()) "Не удалось загрузить данные. Попробуйте снова."
                else "Не удалось выполнить поиск. Попробуйте снова."
                mutableState.value = current.copy(loadingCars = false, carError = error)
            }
        }
    }

    fun retryCatalog() = query(current.query, immediate = true)

    // Переход между экранами сохраняет контекст, нужный для возврата назад.
    fun show(page: DashboardPage, car: Car? = null) {
        if (current.rentalBusy || current.submittingCar) return
        val previous = current.page
        if (previous == DashboardPage.CATALOG || previous == DashboardPage.FAVORITES) carOrigin = previous
        if (page == DashboardPage.BOOKINGS && previous != page && previous != DashboardPage.BOOKING_DETAILS) {
            bookingsOrigin = if (previous == DashboardPage.SETTINGS) DashboardPage.SETTINGS else DashboardPage.CATALOG
        }
        if (page == DashboardPage.RENTAL) rentalFromDetails = previous == DashboardPage.DETAILS
        detailJob?.cancel()
        val account = current.account
        val draft = if (page == DashboardPage.RENTAL) {
            RentalDraft(driver = account?.driverName.orEmpty(), license = account?.license.orEmpty())
        } else current.draft
        mutableState.value = current.copy(page = page, selectedCar = car, draft = draft,
            detailError = null, loadingDetails = false, rentalError = null, submissionMessage = null)
        if (page == DashboardPage.DETAILS) retryDetails()
        if (page == DashboardPage.CATALOG && previous != page) retryCatalog()
        if (page in setOf(DashboardPage.SETTINGS, DashboardPage.RENTAL) && account == null) loadAccount()
    }

    // запрашиваем свежие данные выбранной машины и показываем состояние загрузки.
    fun retryDetails() {
        val car = current.selectedCar ?: return
        detailJob?.cancel()
        mutableState.value = current.copy(loadingDetails = true, detailError = null)
        detailJob = viewModelScope.launch {
            try {
                val fresh = repository.car(car.id)
                mutableState.value = current.copy(selectedCar = fresh, loadingDetails = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = current.copy(loadingDetails = false,
                    detailError = "Не удалось загрузить данные. Попробуйте снова.")
            }
        }
    }

    fun toggleFavorite() {
        val car = current.selectedCar ?: return
        val removing = current.favorites.any { it.id == car.id }
        val error = if (removing) "Не удалось удалить из избранного. Попробуйте снова."
            else "Не удалось добавить в избранное. Попробуйте снова."
        mutate(error) { id -> rentals.toggleFavorite(id, car) }
    }

    // Если начало сдвинулось, окончание остаётся минимум на один день позже.
    fun updateRentalDate(start: Boolean, date: LocalDate) {
        val draft = current.draft
        val updated = if (start) draft.copy(start = date,
            end = maxOf(draft.end, date.plusDays(1))) else draft.copy(end = date)
        mutableState.value = current.copy(draft = updated, rentalError = null)
    }

    fun updateDriver(name: String, license: String) {
        val draft = current.draft
        if (name != draft.driver || license != draft.license) {
            mutableState.value = current.copy(draft = draft.copy(driver = name, license = license))
        }
    }

    // Экран успеха открывается после сохранения заявки в Room.
    fun confirmRental() {
        val car = current.selectedCar ?: return
        val draft = current.draft
        mutate("Не удалось оформить бронирование. Попробуйте снова.") { id ->
            rentals.book(id, car, draft)
            mutableState.value = current.copy(page = DashboardPage.TRIP_SUCCESS, selectedCar = null, draft = RentalDraft())
        }
    }

    fun openBooking(booking: Booking) {
        mutableState.value = current.copy(page = DashboardPage.BOOKING_DETAILS, selectedBookingId = booking.id, rentalError = null)
    }

    // После отмены возвращаемся к списку, который обновляется из Room.
    fun cancelBooking() {
        val bookingId = current.selectedBookingId ?: return
        mutate("Не удалось отменить бронирование. Попробуйте снова.") { id ->
            rentals.cancel(id, bookingId)
            mutableState.value = current.copy(page = DashboardPage.BOOKINGS, selectedBookingId = null)
        }
    }

    private fun mutate(error: String, operation: suspend (String) -> Unit) {
        val id = userId ?: return
        if (current.rentalBusy) return
        mutableState.value = current.copy(rentalBusy = true, rentalError = null)
        mutationJob = viewModelScope.launch {
            try {
                operation(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                mutableState.value = current.copy(rentalError = invalid.message ?: error)
            } catch (_: Exception) {
                mutableState.value = current.copy(rentalError = error)
            } finally {
                if (id == userId) mutableState.value = current.copy(rentalBusy = false)
            }
        }
    }

    fun updateSubmission(transform: (CarSubmission) -> CarSubmission) {
        if (current.submittingCar) return
        val updated = transform(current.submission)
        if (updated != current.submission) {
            mutableState.value = current.copy(submission = updated, submissionMessage = null)
        }
    }

    fun addCarPhotos(uris: List<String>) {
        if (current.page != DashboardPage.CAR_PHOTOS || current.submittingCar || uris.isEmpty()) return
        val updated = current.submission.addPhotos(uris)
        val overflow = (current.submission.photos + uris).distinct().size > CarSubmission.MAX_PHOTOS
        mutableState.value = current.copy(submission = updated,
            submissionMessage = if (overflow) "Можно добавить до пяти фотографий." else null)
    }

    fun advanceCarSubmission() {
        when (current.page) {
            DashboardPage.ADD_CAR -> show(DashboardPage.CAR_ADDRESS)
            DashboardPage.CAR_ADDRESS -> if (current.submission.hasAddress) show(DashboardPage.CAR_INFO)
            DashboardPage.CAR_INFO -> if (current.submission.hasDetails) show(DashboardPage.CAR_PHOTOS)
            DashboardPage.CAR_PHOTOS -> submitCar()
            else -> Unit
        }
    }

    private fun submitCar() {
        if (current.submittingCar || userId == null) return
        val submission = current.submission
        if (!submission.hasAddress || !submission.hasDetails || submission.photos.isEmpty()) return

        mutableState.value = current.copy(submittingCar = true, submissionMessage = null)
        submissionJob = viewModelScope.launch {
            try {
                repository.submitCar(submission)
                mutableState.value = current.copy(page = DashboardPage.CAR_SUCCESS,
                    submission = CarSubmission(), submittingCar = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = current.copy(submittingCar = false,
                    submissionMessage = "Не удалось отправить анкету. Проверьте подключение и повторите попытку.")
            }
        }
    }

    fun back(): Boolean {
        if (current.rentalBusy || current.submittingCar) return true
        when (current.page) {
            DashboardPage.PROFILE -> show(DashboardPage.SETTINGS)
            DashboardPage.ADD_CAR -> {
                mutableState.value = current.copy(submission = CarSubmission())
                show(DashboardPage.SETTINGS)
            }
            DashboardPage.CAR_ADDRESS -> show(DashboardPage.ADD_CAR)
            DashboardPage.CAR_INFO -> show(DashboardPage.CAR_ADDRESS)
            DashboardPage.CAR_PHOTOS -> show(DashboardPage.CAR_INFO)
            DashboardPage.CAR_SUCCESS -> show(DashboardPage.CATALOG)
            DashboardPage.BOOKING_DETAILS -> {
                mutableState.value = current.copy(page = DashboardPage.BOOKINGS, selectedBookingId = null, rentalError = null)
            }
            DashboardPage.BOOKINGS -> show(bookingsOrigin)
            DashboardPage.RENTAL -> if (rentalFromDetails) show(DashboardPage.DETAILS, current.selectedCar) else show(carOrigin)
            DashboardPage.DETAILS -> show(carOrigin)
            DashboardPage.SETTINGS, DashboardPage.FAVORITES, DashboardPage.TRIP_SUCCESS -> show(DashboardPage.CATALOG)
            DashboardPage.CATALOG -> if (current.query.isNotBlank()) query("") else return false
        }
        return true
    }

    fun loadAccount() = accountRequest()
    fun updateAvatar(uri: String) = accountRequest(uri)

    private fun accountRequest(uri: String? = null) {
        if (userId == null || accountJob?.isActive == true) return
        mutableState.value = current.copy(loadingAccount = true, accountError = null)
        accountJob = viewModelScope.launch {
            try {
                if (uri != null) repository.replaceAvatar(uri)
                val account = repository.account()
                val draft = current.draft
                val updated = if (current.page == DashboardPage.RENTAL) draft.copy(
                    driver = draft.driver.ifBlank { account.driverName },
                    license = draft.license.ifBlank { account.license }) else draft
                mutableState.value = current.copy(account = account, loadingAccount = false, draft = updated)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val error = if (uri == null) "Не удалось загрузить профиль."
                else "Не удалось обновить аватар. Попробуйте снова."
                mutableState.value = current.copy(loadingAccount = false, accountError = error)
            }
        }
    }
}
