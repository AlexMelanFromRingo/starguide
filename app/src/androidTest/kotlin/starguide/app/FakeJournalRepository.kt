package starguide.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import starguide.app.data.JournalRepository
import starguide.app.data.JournalWarning
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import starguide.core.journal.JournalFormatException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Журнал в памяти с той же семантикой, что у файлового: сортировка по observedAt убыв., слияние при импорте. */
class FakeJournalRepository(
    initial: List<JournalEntry> = emptyList(),
    warning: JournalWarning? = null,
) : JournalRepository {
    private val state = MutableStateFlow(sorted(initial))
    private val warningState = MutableStateFlow(warning)

    override val entries: StateFlow<List<JournalEntry>> = state.asStateFlow()
    override val warning: StateFlow<JournalWarning?> = warningState.asStateFlow()

    override fun dismissWarning() {
        warningState.value = null
    }

    override suspend fun add(e: JournalEntry) = state.update { list -> sorted(list.filter { it.id != e.id } + e) }

    override suspend fun update(e: JournalEntry) = add(e)

    override suspend fun delete(id: String) = state.update { list -> list.filter { it.id != id } }

    override suspend fun exportTo(out: OutputStream) {
        out.write(JournalCodec.encode(JournalFile(entries = state.value)).toByteArray(Charsets.UTF_8))
        out.flush()
    }

    override suspend fun importFrom(input: InputStream): Result<Int> {
        val incoming = try {
            JournalCodec.decode(input)
        } catch (e: JournalFormatException) {
            return Result.failure(e)
        } catch (e: IOException) {
            return Result.failure(e)
        }
        var added = 0
        state.update { list ->
            val known = list.mapTo(HashSet()) { it.id }
            JournalCodec.merge(JournalFile(entries = list), incoming).entries.also { merged -> added = merged.count { it.id !in known } }
        }
        return Result.success(added)
    }

    private fun sorted(list: List<JournalEntry>) = JournalCodec.merge(JournalFile(), JournalFile(entries = list)).entries
}
