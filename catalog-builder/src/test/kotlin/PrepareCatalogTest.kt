import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PrepareCatalogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun filteredCsvBecomesSearchableBooksWithIndividualCredits() {
        val input = temp.newFile()
        val output = temp.newFile()
        GZIPOutputStream(input.outputStream()).bufferedWriter().use {
            it.write("\uFEFFText#,Type,Language,Title,Authors,Subjects\n")
            it.write("10,Text,en,Wild Waves,Writer,\n")
            it.write("2,Text,fr; en,\"Wild\nWaves\",\"Marín, Alex; Doe, Jane\",Sea; Adventure\n")
            it.write("1,Text,fr,Wild River,,\n")
            it.write("3,Audio,en,Wild Ocean,,\n")
        }
        main(arrayOf(input.path, output.path))
        val catalog = ContentSearch.open(output.inputStream())
        assertEquals(listOf("pg-2", "pg-10"), catalog.search("wild").map { it.id })
        val book = catalog.search("waves marin doe").single()
        assertEquals(2, book.number)
        assertEquals("Wild Waves", book.title)
        assertEquals(listOf("Marín, Alex", "Doe, Jane"), book.metadata.authorsList)
        assertEquals(listOf("Sea", "Adventure"), book.metadata.subjectsList)
        assertEquals(0, book.metadata.chaptersCount)
    }
}
