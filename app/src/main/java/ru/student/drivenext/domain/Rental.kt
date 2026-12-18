package ru.student.drivenext.domain

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.Flow

// Черновик хранит выбранные даты и данные водителя. Сутки считаются между датами.
data class RentalDraft(
    val start: LocalDate = LocalDate.now(RentalTerms.zone).plusDays(1),
    val end: LocalDate = start.plusDays(1),
    val driver: String = "",
    val license: String = ""
) {
    val days get() = ChronoUnit.DAYS.between(start, end)
}

// Здесь собраны учебные тарифы, депозит и время выдачи.
object RentalTerms {
    val zone: ZoneId = ZoneId.of("Europe/Moscow")
    val time: LocalTime = LocalTime.of(10, 0)
    const val insuranceDaily = 500L
    const val deposit = 5000L
    const val demoAddress = "Москва, ул. Тверская, 1 (учебный пункт выдачи)"

    fun startOfRental(date: LocalDate) = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
}

data class Booking(
    val id: Long,
    val car: Car,
    val draft: RentalDraft,
    val insuranceDaily: Long,
    val deposit: Long,
    val cancelled: Boolean
) {
    // Итог включает аренду и страховку за весь период. Депозит учитывается отдельно.
    val rentalCost get() = draft.days * car.price
    val insuranceCost get() = draft.days * insuranceDaily
    val total get() = rentalCost + insuranceCost
    fun isActive(now: Long) = !cancelled && RentalTerms.startOfRental(draft.end) > now
}

interface RentalRepository {
    fun favorites(userId: String): Flow<List<Car>>
    fun bookings(userId: String): Flow<List<Booking>>
    suspend fun toggleFavorite(userId: String, car: Car)
    suspend fun book(userId: String, car: Car, draft: RentalDraft)
    suspend fun cancel(userId: String, id: Long)
}
