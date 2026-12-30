"""Prepare textless Standard Ebooks portraits during online catalog refresh."""
from http.client import IncompleteRead
from io import BytesIO
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

from PIL import Image, ImageOps

import catalog
import github

MAX_COVER_BYTES = 4 * 1024 * 1024


def read_cover(stream):
    data = stream.read(MAX_COVER_BYTES + 1)
    if len(data) > MAX_COVER_BYTES:
        return None
    return data


def thumbnail(data):
    with Image.open(BytesIO(data), formats=["JPEG"]) as image:
        image.draft("RGB", (48, 72))
        portrait = ImageOps.fit(image.convert("RGB"), (48, 72), Image.Resampling.LANCZOS)
        portrait.info.clear()
        output = BytesIO()
        portrait.save(output, "WEBP", quality=20)
        return output.getvalue()


def download(slug):
    slug = catalog.normalize_slug(slug)
    repo = github.repository(slug)
    url = f"https://raw.githubusercontent.com/standardebooks/{repo}/master/images/cover.jpg"
    for attempt in range(4):
        try:
            with urlopen(url, timeout=60) as response:
                data = read_cover(response)
                # A bounded HTTPResponse.read can return early without raising.
                if data is not None and response.length:
                    raise IncompleteRead(data, response.length)
                return data
        except HTTPError as exc:
            if exc.code == 404:
                return None
            if attempt == 3 or (exc.code < 500 and exc.code != 429):
                raise
        except (URLError, TimeoutError, IncompleteRead, ConnectionResetError):
            if attempt == 3:
                raise
        time.sleep(2 ** attempt)


def refresh(books, cache, force=False):
    def load(book):
        slug = catalog.normalize_slug(book.source.external_id, allow_url=True)
        path = cache / (book.id + ".jpg")
        cached = path.exists() and not force
        if cached:
            with path.open("rb") as stream:
                data = read_cover(stream)
        else:
            data = download(slug)
        if data is None:
            path.unlink(missing_ok=True)
            return None
        try:
            encoded = thumbnail(data)
        except (OSError, ValueError, Image.DecompressionBombError) as exc:
            path.unlink(missing_ok=True)
            print(f"Skipping unreadable cover for {slug}: {exc}", flush=True)
            return None
        if not cached:
            with catalog.atomic_write(path) as stream:
                stream.write(data)
        return encoded

    # After the backfill, few covers need fetching. Download one at a time
    # to reduce the chance of hitting GitHub's rate limits.
    for book in books:
        if not force and book.cover_art.thumbnail_webp:
            continue
        encoded = load(book)
        if encoded:
            book.cover_art.thumbnail_webp = encoded
        else:
            book.ClearField("cover_art")
