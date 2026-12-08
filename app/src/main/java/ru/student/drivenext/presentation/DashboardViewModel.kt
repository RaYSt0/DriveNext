package ru.student.drivenext.presentation

import android.content.SharedPreferences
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
import ru.student.drivenext.domain.DashboardRepository
import ru.student.drivenext.domain.SessionRepository

enum class DashboardPage { CATALOG, SETTINGS, PROFILE, BOOKINGS, ADD_CAR, DETAILS, RENTAL }

data class DashboardState(
    val page: DashboardPage = DashboardPage.CATALOG,
    val query: String = "",
    val cars: List<Car> = emptyList(),
    val loadingCars: Boolean = false,
    val carError: String? = null,
    val account: Account? = null,
    val loadingAccount: Boolean = false,
    val accountError: String? = null,
    val selectedCar: Car? = null
)

class DashboardViewModel(
    private val repository: DashboardRepository,
    private val session: SessionRepository,
    private val preferences: SharedPreferences
) : ViewModel() {
    private val mutableState = MutableLiveData(DashboardState())
    val state: LiveData<DashboardState> = mutableState
    private val current get() = checkNotNull(mutableState.value)
    private var userId: String? = null
    private var catalogJob: Job? = null
    private var accountJob: Job? = null
    private var rentalFromDetails = false
    private var bookingsOrigin = DashboardPage.SETTINGS

    fun open() {
        val id = session.userId() ?: return
        if (id == userId) return
        reset()
        userId = id
        query(preferences.getString("query_$id", "").orEmpty(), immediate = true)
    }

    fun reset() {
        userId = null
        catalogJob?.cancel()
        accountJob?.cancel()
        mutableState.value = DashboardState()
    }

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

    fun show(page: DashboardPage, car: Car? = null) {
        if (page == DashboardPage.RENTAL) rentalFromDetails = current.page == DashboardPage.DETAILS
        if (page == DashboardPage.BOOKINGS && current.page != page) {
            bookingsOrigin = if (current.page == DashboardPage.SETTINGS) DashboardPage.SETTINGS else DashboardPage.CATALOG
        }
        val previous = current.page
        mutableState.value = current.copy(page = page, selectedCar = car)
        if (page == DashboardPage.CATALOG && previous != page) retryCatalog()
        if (page == DashboardPage.SETTINGS && current.account == null) loadAccount()
    }

    fun back(): Boolean {
        when (current.page) {
            DashboardPage.PROFILE, DashboardPage.ADD_CAR -> show(DashboardPage.SETTINGS)
            DashboardPage.BOOKINGS -> show(bookingsOrigin)
            DashboardPage.DETAILS, DashboardPage.RENTAL -> {
                if (current.page == DashboardPage.RENTAL && rentalFromDetails) {
                    mutableState.value = current.copy(page = DashboardPage.DETAILS)
                } else show(DashboardPage.CATALOG)
            }
            DashboardPage.SETTINGS -> show(DashboardPage.CATALOG)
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
                mutableState.value = current.copy(account = account, loadingAccount = false)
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
