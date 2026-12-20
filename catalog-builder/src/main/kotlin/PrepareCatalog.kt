import java.io.File
import java.net.URI
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import morsebook.v1.Book
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.apache.commons.csv.CSVFormat

private val whitespace = Regex("\\s+")
private fun String.clean() = trim().replace(whitespace, " ")
private fun String.credits() = split(';').map { it.clean() }.filter { it.isNotEmpty() }

fun main(args: Array<String>) {
    val (snapshot, output) = args.map(::File)
    if (!snapshot.exists()) {
        val url = URI("https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz").toURL()
        val connection = url.openConnection().apply { connectTimeout = 60_000; readTimeout = 60_000 }
        snapshot.parentFile.mkdirs()
        val partial = File(snapshot.parentFile, snapshot.name + ".part")
        connection.getInputStream().use { input -> partial.outputStream().use { input.copyTo(it) } }
        check(partial.renameTo(snapshot))
    }
    val csv = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get()
    val books = GZIPInputStream(snapshot.inputStream()).bufferedReader().use { reader ->
        reader.mark(1)
        if (reader.read() != 0xfeff) reader.reset()
        csv.parse(reader).asSequence()
            .filter { it["Type"] == "Text" && it["Language"].split(';').any { lang -> lang.trim() == "en" } }
            .map { row ->
                val number = row["Text#"].toInt()
                val title = row["Title"].clean()
                require(number > 0 && title.isNotBlank())
                Book.newBuilder().setId("pg-$number").setTitle(title)
                    .addSources(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId(number.toString()))
                    .addAllAuthors(row["Authors"].credits())
                    .addAllSubjects(row["Subjects"].credits()).build()
            }.toList()
    }
    require(books.isNotEmpty()) { "Gutenberg catalog contains no English texts" }
    output.parentFile.mkdirs()
    GZIPOutputStream(output.outputStream().buffered()).buffered().use { stream ->
        books.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Book::getTitle)
            .thenBy { it.getSources(0).externalId.toInt() }).forEach { it.writeDelimitedTo(stream) }
    }
}
