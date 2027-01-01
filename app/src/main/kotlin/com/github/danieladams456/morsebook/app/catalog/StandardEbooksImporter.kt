package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.git.GitPartialClient
import com.github.danieladams456.morsebook.app.git.GitProtocolException
import com.github.danieladams456.morsebook.catalog.InvalidEpub
import com.github.danieladams456.morsebook.catalog.readStandardEbook
import com.github.danieladams456.morsebook.catalog.standardEbooksRepository
import com.github.danieladams456.morsebook.catalog.standardEbooksUrl
import morsebook.v1.Book
import okhttp3.Call
import okhttp3.OkHttpClient
import org.xml.sax.SAXException

internal fun enterStandardEbooksDir(dir: String): Boolean =
    dir == "src" ||
        dir == "src/META-INF" ||
        dir == "src/epub" ||
        (dir.startsWith("src/epub/") && dir != "src/epub/images" && !dir.startsWith("src/epub/images/"))

internal fun includeStandardEbooksFile(path: String): Boolean =
    path == "src/META-INF/container.xml" ||
        (path.startsWith("src/epub/") && (
            (path.endsWith(".opf") && '/' !in path.substring("src/epub/".length)) ||
                (path.endsWith(".xhtml") && !path.startsWith("src/epub/images/"))
        ))

internal class StandardEbooksImporter(
    private val git: GitPartialClient,
) : BookImporter {
    internal val callFactory: Call.Factory get() = git.callFactory

    constructor(callFactory: Call.Factory) : this(GitPartialClient(callFactory))
    constructor(client: OkHttpClient) : this(GitPartialClient(client))

    override suspend fun importBook(book: Book): ImportedBook {
        val canonicalUrl = requireNotNull(book.standardEbooksUrl())
        val repo = requireNotNull(book.standardEbooksRepository())
        val snapshot = try {
            git.fetchFiles(
                repoUrl = "https://github.com/standardebooks/$repo.git",
                enterDir = ::enterStandardEbooksDir,
                includeFile = ::includeStandardEbooksFile,
            )
        } catch (failure: GitProtocolException) {
            throw ConversionFailure(failure.message ?: "Invalid Git repository data", failure)
        }
        val epubFiles = buildMap(snapshot.files.size) {
            for ((path, bytes) in snapshot.files) {
                if (path.startsWith("src/")) put(path.removePrefix("src/"), bytes)
            }
        }
        val edition = try {
            readStandardEbook(epubFiles, canonicalUrl, revisionOverride = snapshot.commitSha)
        } catch (failure: InvalidEpub) {
            throw ConversionFailure(failure.message ?: "Invalid EPUB", failure)
        } catch (failure: SAXException) {
            throw ConversionFailure("Invalid EPUB XML", failure)
        }
        return ImportedBook(edition.chapters, edition.revision)
    }
}
