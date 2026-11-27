package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.example.TradeRecord
import com.example.TradeStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class TradeStatusConverter {
    @TypeConverter
    fun fromStatus(status: TradeStatus): String = status.name

    @TypeConverter
    fun toStatus(value: String): TradeStatus =
        runCatching { TradeStatus.valueOf(value) }.getOrDefault(TradeStatus.OPEN)
}

@Entity(tableName = "trades")
data class TradeEntity(
    @PrimaryKey val id: String,
    val symbol: String,
    val direction: String,
    val entryPriceLabel: String,
    val targetPriceLabel: String,
    val stopLossLabel: String,
    val entryPriceValue: Double,
    val targetPriceValue: Double,
    val stopLossValue: Double,
    val exitPriceValue: Double?,
    val riskAmount: Double,
    val positionSizeLabel: String,
    val positionUnits: Double,
    val lotSize: Double,
    val isTomanMarket: Boolean,
    val platform: String,
    val pnl: Double,
    val status: TradeStatus,
    val timestampLabel: String,
    val timestampMs: Long,
    val riskReward: String
)

@Dao
interface JournalDao {
    @Query("SELECT * FROM trades ORDER BY timestampMs DESC")
    fun observeAllTrades(): Flow<List<TradeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrade(entity: TradeEntity)

    @Query("SELECT * FROM trades WHERE id = :id LIMIT 1")
    suspend fun getTradeById(id: String): TradeEntity?

    @Query("DELETE FROM trades")
    suspend fun clearAllTrades()
}

@Database(entities = [TradeEntity::class], version = 1, exportSchema = false)
@TypeConverters(TradeStatusConverter::class)
abstract class TradeJournalDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao

    companion object {
        @Volatile
        private var INSTANCE: TradeJournalDatabase? = null

        fun getDatabase(context: Context): TradeJournalDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    TradeJournalDatabase::class.java,
                    "quantpro_journal.db"
                ).fallbackToDestructiveMigration(dropAllTables = true).build()
                INSTANCE = instance
                instance
            }
        }
    }
}

class JournalRepository(private val dao: JournalDao) {
    fun observeTrades(): Flow<List<TradeRecord>> {
        return dao.observeAllTrades().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    suspend fun upsert(record: TradeRecord) {
        dao.upsertTrade(record.toEntity())
    }

    suspend fun clearAll() {
        dao.clearAllTrades()
    }
}

fun TradeEntity.toDomain(): TradeRecord = TradeRecord(
    id = id,
    symbol = symbol,
    direction = direction,
    entryPrice = entryPriceLabel,
    targetPrice = targetPriceLabel,
    stopLoss = stopLossLabel,
    riskAmount = riskAmount,
    positionSize = positionSizeLabel,
    pnl = pnl,
    status = status,
    timestamp = timestampLabel,
    riskReward = riskReward,
    entryPriceValue = entryPriceValue,
    targetPriceValue = targetPriceValue,
    stopLossValue = stopLossValue,
    exitPriceValue = exitPriceValue,
    positionUnits = positionUnits,
    lotSize = lotSize,
    isTomanMarket = isTomanMarket,
    platform = platform,
    timestampMs = timestampMs
)

fun TradeRecord.toEntity(): TradeEntity = TradeEntity(
    id = id,
    symbol = symbol,
    direction = direction,
    entryPriceLabel = entryPrice,
    targetPriceLabel = targetPrice,
    stopLossLabel = stopLoss,
    entryPriceValue = entryPriceValue,
    targetPriceValue = targetPriceValue,
    stopLossValue = stopLossValue,
    exitPriceValue = exitPriceValue,
    riskAmount = riskAmount,
    positionSizeLabel = positionSize,
    positionUnits = positionUnits,
    lotSize = lotSize,
    isTomanMarket = isTomanMarket,
    platform = platform,
    pnl = pnl,
    status = status,
    timestampLabel = timestamp,
    timestampMs = timestampMs,
    riskReward = riskReward
)
