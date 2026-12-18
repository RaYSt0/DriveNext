package ru.student.drivenext.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import ru.student.drivenext.domain.Car
import ru.student.drivenext.domain.RentalDraft

@RunWith(AndroidJUnit4::class)
class RentalDatabaseTest {
    @Test
    fun bookingAndFavoritePersistAcrossDatabaseReopenAndAreScopedToOwner() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "rental-test-${System.nanoTime()}"
        val car = Car(17, "Kia", "Rio", 2500, "Автомат", "Бензин", 5)
        val draft = RentalDraft(driver = "Иванов Иван", license = "0000000000")
        suspend fun withDatabase(block: suspend (RoomRentalRepository) -> Unit) {
            val database = Room.databaseBuilder(context, RentalDatabase::class.java, name).build()
            try {
                block(RoomRentalRepository(database))
            } finally {
                database.close()
            }
        }

        try {
            withDatabase { repo ->
                repo.toggleFavorite("owner", car)
                repo.book("owner", car, draft)
                try {
                    repo.book("owner", car, draft)
                    fail("Overlapping booking succeeded")
                } catch (_: IllegalArgumentException) {
                    // The duplicate overlaps the original booking.
                }
            }

            withDatabase { repo ->
                assertEquals(listOf(car), repo.favorites("owner").first())
                assertTrue(repo.favorites("other").first().isEmpty())
                assertTrue(repo.bookings("other").first().isEmpty())
                val booking = repo.bookings("owner").first().single()
                assertEquals(3000L, booking.total)
                assertTrue(booking.isActive(System.currentTimeMillis()))
                try {
                    repo.cancel("other", booking.id)
                    fail("Another account cancelled the booking")
                } catch (_: IllegalStateException) {
                    // Only the owner can cancel the booking.
                }
                repo.cancel("owner", booking.id)
                assertTrue(repo.bookings("owner").first().single().cancelled)
                repo.toggleFavorite("owner", car)
                assertTrue(repo.favorites("owner").first().isEmpty())
                repo.book("owner", car, draft)
                assertEquals(2, repo.bookings("owner").first().size)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
