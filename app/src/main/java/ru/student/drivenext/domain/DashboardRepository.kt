package ru.student.drivenext.domain

import android.graphics.Bitmap

data class Car(val id: Long, val make: String, val model: String, val price: Int,
    val transmission: String, val fuel: String, val seats: Int, val address: String = RentalTerms.demoAddress) {
    val title get() = "$make $model"
    val characteristics get() = "$transmission · $fuel · Мест: $seats"
    val rate get() = "$price ₽ / сутки"
}

data class Account(val name: String, val email: String, val avatar: Bitmap?,
    val driverName: String = name, val license: String = "")

interface DashboardRepository {
    suspend fun cars(query: String): List<Car>
    suspend fun car(id: Long): Car
    suspend fun account(): Account
    suspend fun replaceAvatar(uri: String)
    suspend fun submitCar(submission: CarSubmission)
}
