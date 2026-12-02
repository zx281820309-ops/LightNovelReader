package indi.dmzz_yyhyy.lightnovelreader.data.statistics

import com.github.michaelbull.result.Result
import indi.dmzz_yyhyy.lightnovelreader.data.book.BookRepository
import indi.dmzz_yyhyy.lightnovelreader.data.epub.LocalEpubConstants
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.dao.BookRecordDao
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.dao.DailyCountDao
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.entity.BookRecordEntity
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.entity.DailyCountEntity
import indi.dmzz_yyhyy.lightnovelreader.data.web.WebBookDataSourceProvider
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.error.WebRequestError
import io.nightfish.lightnovelreader.api.identifier.Identifier
import kotlinx.coroutines.flow.Flow
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

@Suppress("unused")
@Singleton
class StatsRepository @Inject constructor(
    private val sourceProvider: WebBookDataSourceProvider,
    private val bookRecordDao: BookRecordDao,
    private val dailyCountDao: DailyCountDao,
    private val bookRepository: BookRepository
) {
    private val bookReadTimeBuffer = mutableMapOf<Identifier.Book, Pair<LocalTime, Int>>()

    suspend fun accumulateBookReadTime(bookId: Identifier.Book, seconds: Int) {
        if (seconds < 0) {
            bookReadTimeBuffer.keys.toList().forEach { _ ->
                clearBookReadTimeBuffer(bookId)
                bookReadTimeBuffer.remove(bookId)
            }
            return
        }
        val current = bookReadTimeBuffer[bookId] ?: Pair(LocalTime.now(), 0)
        val newTotal = current.second + seconds
        bookReadTimeBuffer[bookId] = current.copy(second = newTotal)

        if (newTotal >= 60 || Duration.between(current.first, LocalTime.now()).seconds >= 60) {
            clearBookReadTimeBuffer(bookId)
        }
    }

    private suspend fun clearBookReadTimeBuffer(bookId: Identifier.Book) {
        val (startTime, totalSeconds) = bookReadTimeBuffer[bookId] ?: return

        updateReadingStatistics(
            ReadingStatsUpdate(
                bookId = bookId,
                secondDelta = totalSeconds,
                localTime = startTime,
                readEventDelta = 0
            )
        )

        bookReadTimeBuffer.clear()
    }

    private fun activeStatsNamespaces(): List<String> = listOf(
        sourceProvider.value.id.sourceNamespace,
        LocalEpubConstants.SOURCE_NAMESPACE
    ).distinct()

    private fun mergeCounts(a: Count, b: Count): Count = Count().apply {
        for (hour in 0..23) {
            setMinute(hour, (a.getMinute(hour) + b.getMinute(hour)).coerceAtMost(60))
        }
    }

    suspend fun getBookRecords(
        start: LocalDate,
        end: LocalDate? = null
    ): Map<LocalDate, List<BookRecord>> {
        val namespaces = activeStatsNamespaces()
        return if (end == null) {
            namespaces.flatMap { bookRecordDao.getBookRecordsForDate(start, it) }
                .map { it.toData(bookRepository) }
                .takeIf { it.isNotEmpty() }
                ?.let { mapOf(start to it) }
                ?: emptyMap()
        } else {
            namespaces.flatMap { bookRecordDao.getBookRecordsBetweenDates(start, end, it) }
                .map { it.toData(bookRepository) }
                .groupBy { it.date }
                .filterValues { it.isNotEmpty() }
        }
    }

    suspend fun getDailyCounts(start: LocalDate, end: LocalDate): Map<LocalDate, Count> {
        val merged = linkedMapOf<LocalDate, Count>()
        activeStatsNamespaces().flatMap { dailyCountDao.getBetween(start, end, it) }.forEach { entity ->
            val current = merged[entity.date]
            merged[entity.date] = if (current == null) entity.timeCount else mergeCounts(current, entity.timeCount)
        }
        return merged
    }

    suspend fun getAllDailyCounts(): Map<LocalDate, Count> {
        val merged = linkedMapOf<LocalDate, Count>()
        activeStatsNamespaces().flatMap { dailyCountDao.getAll(it) }.forEach { entity ->
            val current = merged[entity.date]
            merged[entity.date] = if (current == null) entity.timeCount else mergeCounts(current, entity.timeCount)
        }
        return merged
    }

    suspend fun getAllBookRecords(): List<BookRecord> {
        val flows = mutableMapOf<Identifier.Book, Flow<Result<BookInformation, WebRequestError>>>()
        return activeStatsNamespaces().flatMap { bookRecordDao.getAllBookRecords(it) }
            .map { record ->
                val flow = flows.getOrPut(record.bookId) { bookRepository.getBookInformationFlow(record.bookId) }
                record.toData(bookRepository, flow)
            }
    }

    suspend fun getTotalReadingSummary(): TotalReadingSummary {
        val dailyCounts = getAllDailyCounts().values
        val records = activeStatsNamespaces().flatMap { bookRecordDao.getAllBookRecords(it) }
        val totalMinutes = dailyCounts.sumOf { it.getTotalMinutes() }
        val totalReadCount = records.sumOf { it.reads }
        return TotalReadingSummary(
            totalMinutes = totalMinutes,
            totalReadCount = totalReadCount
        )
    }

    suspend fun updateReadingStatistics(update: ReadingStatsUpdate) {
        val today = LocalDate.now()

        val existingDailyCount = dailyCountDao.getByDate(today, update.bookId.namespace)
            ?: DailyCountEntity(update.bookId.namespace, today, Count())
        val updatedDailyCount = existingDailyCount.copy(
            timeCount = updateCount(existingDailyCount.timeCount, update)
        )
        dailyCountDao.insert(updatedDailyCount)

        val existingRecord = bookRecordDao.getBookRecordByIdAndDate(update.bookId, today)
            ?: createRecordEntity(update.bookId, today)

        val updatedRecord = existingRecord.copy(
            reads = existingRecord.reads + update.readEventDelta,
            seconds = existingRecord.seconds + update.secondDelta,
            lastSeen = update.localTime,
        )
        bookRecordDao.insertBookRecord(updatedRecord)
        bookReadTimeBuffer.clear()
    }

    suspend fun markBookFinished(bookId: Identifier.Book) {
        val today = LocalDate.now()
        val existingRecord = bookRecordDao.getBookRecordByIdAndDate(bookId, today)
            ?: createRecordEntity(bookId, today)

        if (!existingRecord.isFinished) {
            bookRecordDao.insertBookRecord(existingRecord.copy(isFinished = true))
        }
    }

    suspend fun markBookFavorited(bookId: Identifier.Book) {
        val today = LocalDate.now()
        val existingRecord = bookRecordDao.getBookRecordByIdAndDate(bookId, today)
            ?: createRecordEntity(bookId, today)

        if (!existingRecord.isFavorited) {
            bookRecordDao.insertBookRecord(existingRecord.copy(isFavorited = true))
        }
    }

    suspend fun getBookFirstReadDate(bookId: Identifier.Book): LocalDate? =
        bookRecordDao.getFirstReadDate(bookId)

    suspend fun getBookFinishedDate(bookId: Identifier.Book): LocalDate? =
        bookRecordDao.getFirstFinishedDate(bookId)

    suspend fun getBookFirstReadDateMap(): Map<Identifier.Book, LocalDate> =
        activeStatsNamespaces().flatMap { bookRecordDao.getFirstReadDates(it) }
            .associate { it.bookId to it.date }

    suspend fun getBookFirstFinishedDateMap(): Map<Identifier.Book, LocalDate> =
        activeStatsNamespaces().flatMap { bookRecordDao.getFirstFinishedDates(it) }
            .associate { it.bookId to it.date }

    suspend fun getBookFavoriteDateMap(): Map<Identifier.Book, LocalDate> =
        activeStatsNamespaces().flatMap { bookRecordDao.getFirstFavoritedDates(it) }
            .associate { it.bookId to it.date }

    private fun createRecordEntity(bookId: Identifier.Book, date: LocalDate): BookRecordEntity =
        BookRecordEntity(
            bookId = bookId,
            date = date,
            reads = 0,
            seconds = 0,
            isFinished = false,
            isFavorited = false,
            firstSeen = LocalTime.now(),
            lastSeen = LocalTime.now(),
        )

    private fun updateCount(count: Count, update: ReadingStatsUpdate): Count {
        val minutesDelta = update.secondDelta / 60
        if (minutesDelta > 0) {
            val hour = update.localTime.hour
            val totalMinutes = count.getMinute(hour) + minutesDelta
            count.setMinute(hour, totalMinutes.coerceAtMost(60))
        }
        return count
    }

    suspend fun clear() {
        bookRecordDao.clear(sourceProvider.value.id.sourceNamespace)
        dailyCountDao.clear(sourceProvider.value.id.sourceNamespace)
    }
}
