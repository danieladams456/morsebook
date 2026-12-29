"""Shared #55 matching and ordering for the study and the published catalog."""

from collections import defaultdict
import unicodedata

from gutenberg_splitting import fold
from morsebook.v1.book_pb2 import Book, PROJECT_GUTENBERG


def full_title(book):
    return f"{book.title} {book.subtitle}" if book.subtitle else book.title


def key(book):
    names = tuple(sorted(filter(None, map(fold, book.authors))))
    return fold(full_title(book)), names


def book_quality(*, has_cover):
    return 60 if has_cover else 40


def result_order(group):
    book = group[0]
    title = unicodedata.normalize("NFD", book.title)
    title = "".join(c for c in title if not unicodedata.category(c).startswith("M"))
    return -book.quality, title.lower(), book.id


def preference(book):
    if book.source.type == PROJECT_GUTENBERG:
        return (-book.quality, 1, -int(book.source.external_id))
    return (-book.quality, 0, book.source.external_id)


def group_key(book):
    title, names = key(book)
    if title and names and names not in {("anonymous",), ("various",)}:
        return title, names
    return None


def generate_groups(sources):
    """Materialize scored catalog editions without modifying provider inputs."""
    groups = defaultdict(list)
    for source in sources:
        book = Book(id=source.id, title=source.title, authors=source.authors,
                    subjects=source.subjects, source=source.source,
                    quality=book_quality(has_cover=source.has_cover))
        if source.subtitle:
            book.subtitle = source.subtitle
        if source.HasField("cover_art"):
            book.cover_art.CopyFrom(source.cover_art)
        groups[group_key(book) or book.id].append(book)
    for group in groups.values():
        group.sort(key=preference)
    return sorted(groups.values(), key=result_order)
