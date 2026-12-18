package ru.student.drivenext.domain

import java.time.Year
import java.util.UUID

enum class Transmission(val label: String) {
    AUTOMATIC("Автомат"),
    MANUAL("Механика"),
    CVT("Вариатор"),
    ROBOTIC("Робот")
}

data class CarSubmission(
    val id: String = UUID.randomUUID().toString(),
    val address: String = "",
    val year: String = "",
    val make: String = "",
    val model: String = "",
    val transmission: Transmission? = null,
    val mileage: String = "",
    val description: String = "",
    val photos: List<String> = emptyList()
) {
    val hasAddress get() = address.isNotBlank()
    val hasDetails get() =
        year.toIntOrNull()?.let { it in 1886..(Year.now().value + 1) } == true &&
            make.isNotBlank() && model.isNotBlank() && transmission != null &&
            mileage.toIntOrNull()?.let { it >= 0 } == true && description.isNotBlank()

    fun addPhotos(uris: List<String>) = copy(photos = (photos + uris).distinct().take(MAX_PHOTOS))

    companion object {
        const val MAX_PHOTOS = 5
    }
}
