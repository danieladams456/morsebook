"""Prepare textless Standard Ebooks portraits during online catalog refresh."""
from concurrent.futures import ThreadPoolExecutor
from http.client import IncompleteRead
from io import BytesIO
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

from PIL import Image, ImageOps

import catalog
import github


def thumbnail(data):
    with Image.open(BytesIO(data), formats=["JPEG"]) as image:
        image.draft("RGB", (48, 72))
        portrait = ImageOps.fit(image.convert("RGB"), (48, 72), Image.Resampling.LANCZOS)
        portrait.info.clear()
        output = BytesIO()
        portrait.save(output, "WEBP", quality=20)
        return output.getvalue()


def download(slug):
    repo = github.repository(slug)
    url = f"https://raw.githubusercontent.com/standardebooks/{repo}/master/images/cover.jpg"
    for attempt in range(4):
        try:
            with urlopen(url, timeout=60) as response:
                return response.read()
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
        slug = book.source.external_id.removeprefix(catalog.BASE)
        path = cache / (book.id + ".jpg")
        cached = path.exists() and not force
        data = path.read_bytes() if cached else download(slug)
        if data is None:
            path.unlink(missing_ok=True)
            return None
        try:
            encoded = thumbnail(data)
        except (OSError, ValueError) as exc:
            path.unlink(missing_ok=True)
            print(f"Skipping unreadable cover for {slug}: {exc}", flush=True)
            return None
        if not cached:
            with catalog.atomic_write(path) as stream:
                stream.write(data)
        return encoded

    pending = [book for book in books if force or not book.cover_art.thumbnail_webp]
    with ThreadPoolExecutor(max_workers=6) as pool:
        for book, encoded in zip(pending, pool.map(load, pending)):
            if encoded:
                book.cover_art.thumbnail_webp = encoded
            else:
                book.ClearField("cover_art")
