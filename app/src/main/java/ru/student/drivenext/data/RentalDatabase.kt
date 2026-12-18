package ru.student.drivenext.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import java.time.LocalDate
import kotlinx.coroutines.flow.map
import ru.student.drivenext.domain.Booking
import ru.student.drivenext.domain.Car
import ru.student.drivenext.domain.RentalDraft
import ru.student.drivenext.domain.RentalRepository
import ru.student.drivenext.domain.RentalTerms

// В избранном храним копию карточки. Ключ состоит из ID аккаунта и ID автомобиля.
@Entity(tableName = "favorites", primaryKeys = ["userId", "car_id"])
data class FavoriteRow(val userId: String, @Embedded(prefix = "car_") val car: Car)

// Заявка хранит данные машины, водителя, даты и тарифы на момент оформления.
@Entity(tableName = "bookings")
data class BookingRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: String,
    @Embedded(prefix = "car_") val car: Car,
    val startDay: Long,
    val endDay: Long,
    val endMillis: Long,
    val driverName: String,
    val license: String,
    val insuranceDaily: Long,
    val deposit: Long,
    val cancelled: Boolean = false
) {
    fun toBooking() = Booking(id, car,
        RentalDraft(LocalDate.ofEpochDay(startDay), LocalDate.ofEpochDay(endDay), driverName, license),
        insuranceDaily, deposit, cancelled)
}

// DAO читает записи по владельцу, а Flow сообщает об изменениях списка.
@Dao
interface RentalDao {
    @Query("SELECT * FROM favorites WHERE userId = :owner ORDER BY car_make, car_model")
    fun favorites(owner: String): kotlinx.coroutines.flow.Flow<List<FavoriteRow>>

    @Insert
    suspend fun addFavorite(row: FavoriteRow)

    @Query("DELETE FROM favorites WHERE userId = :owner AND car_id = :carId")
    suspend fun removeFavorite(owner: String, carId: Long): Int

    @Query("SELECT * FROM bookings WHERE userId = :owner ORDER BY startDay DESC, id DESC")
    fun bookings(owner: String): kotlinx.coroutines.flow.Flow<List<BookingRow>>

    @Query("""SELECT EXISTS(SELECT 1 FROM bookings WHERE userId = :owner AND car_id = :carId
        AND cancelled = 0 AND startDay < :endDay AND endDay > :startDay)""")
    suspend fun hasOverlap(owner: String, carId: Long, startDay: Long, endDay: Long): Boolean

    @Insert
    suspend fun insertBooking(row: BookingRow)

    @Query("UPDATE bookings SET cancelled = 1 WHERE userId = :owner AND id = :id AND cancelled = 0 AND endMillis > :now")
    suspend fun cancelBooking(owner: String, id: Long, now: Long): Int
}

@Database(entities = [FavoriteRow::class, BookingRow::class], version = 1, exportSchema = false)
abstract class RentalDatabase : RoomDatabase() {
    abstract fun rentalDao(): RentalDao

    companion object {
        // Один экземпляр базы на процесс. synchronized защищает от одновременного создания.
        @Volatile private var instance: RentalDatabase? = null

        fun open(context: Context): RentalDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, RentalDatabase::class.java, "drivenext_rentals")
                .build().also { instance = it }
        }
    }
}

class RoomRentalRepository(private val db: RentalDatabase) : RentalRepository {
    private val dao = db.rentalDao()

    override fun favorites(userId: String) = dao.favorites(userId).map { rows -> rows.map(FavoriteRow::car) }
    override fun bookings(userId: String) = dao.bookings(userId).map { rows -> rows.map(BookingRow::toBooking) }

    // Если запись была, удаляем её. Иначе добавляем в избранное.
    override suspend fun toggleFavorite(userId: String, car: Car) = db.withTransaction {
        if (dao.removeFavorite(userId, car.id) == 0) dao.addFavorite(FavoriteRow(userId, car))
    }

    // В одной транзакции проверяем пересечение дат и записываем бронирование.
    override suspend fun book(userId: String, car: Car, draft: RentalDraft) {
        db.withTransaction {
            require(draft.days > 0 && RentalTerms.startOfRental(draft.start) >= System.currentTimeMillis()) {
                "Выберите будущую дату начала и более позднюю дату окончания."
            }
            require(draft.driver.trim().contains(' ') && draft.license.matches(Regex("[0-9]{10}"))) {
                "Укажите ФИО и 10 цифр водительского удостоверения."
            }
            val start = draft.start.toEpochDay()
            val end = draft.end.toEpochDay()
            require(!dao.hasOverlap(userId, car.id, start, end)) { "Этот автомобиль уже забронирован вами на выбранные даты." }
            dao.insertBooking(BookingRow(userId = userId, car = car, startDay = start, endDay = end,
                endMillis = RentalTerms.startOfRental(draft.end), driverName = draft.driver.trim(),
                license = draft.license, insuranceDaily = RentalTerms.insuranceDaily, deposit = RentalTerms.deposit))
        }
    }

    // DAO меняет статус только у действующей заявки владельца.
    override suspend fun cancel(userId: String, id: Long) {
        check(dao.cancelBooking(userId, id, System.currentTimeMillis()) == 1) {
            "Это бронирование больше нельзя отменить."
        }
    }
}
