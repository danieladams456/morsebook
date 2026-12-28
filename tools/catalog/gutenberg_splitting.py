"""Normalize Project Gutenberg LCNAF author credits and raw CSV titles/subtitles.

Project Gutenberg's CSV catalog exports Library of Congress Name Authority File
(LCNAF) headings for authors (inverted ``Last, First`` names, life dates,
parenthetical expansions, nobility/honorific qualifiers, and bracketed relator
roles) and encodes subtitles via raw line breaks, colons, or Victorian
``; or`` clauses. Standard Ebooks already supplies clean display creators and
canonical OPF subtitles, so these rules run only on Project Gutenberg inputs.
"""

import re
import unicodedata

# --- Shared text helpers ---


def clean_whitespace(value):
    """Strip invisible Unicode format/bidi controls and collapse whitespace."""
    cleaned = "".join(ch for ch in value if unicodedata.category(ch) != "Cf")
    return " ".join(cleaned.split())


def fold(value):
    """Case- and accent-fold a string into alphanumeric words."""
    folded = unicodedata.normalize("NFKD", value.casefold())
    folded = "".join(ch for ch in folded if not unicodedata.combining(ch))
    return " ".join(re.findall(r"[^\W_]+", folded))


# --- LCNAF author grammar ---

_ROLE_RE = re.compile(r"\s*\[([^]]+)\]$")

# Visual/production roles dropped in favor of literary roles when a book has no
# unbracketed primary author (Morsebook is an audio/text app without images).
_VISUAL_ROLES = frozenset({
    "Artist",
    "Book designer",
    "Engraver",
    "Illustrator",
    "Photographer",
    "Printer",
    "Publisher",
})

# Trailing LCNAF $d date segments:
#   1775-1817, -1817, 1946-, 46-120?, 428? BCE-348? BCE,
#   active 1799-1828, active 12th century, fl. 1500-1550, ca. 1400, etc.
_ERA = r"(?:\s*(?:B\.?C\.?E?\.?|A\.?D\.?|C\.?E\.?))"
_DATE_PREFIX = (
    r"(?:(?:ca\.|c\.|fl\.|active|b\.|d\.|born|died|flourished|"
    r"approximately|circa|probably|before|after)\s+)"
)
_CENTURY = rf"\d{{1,4}}(?:st|nd|rd|th)?\s*(?:century|cent\.?){_ERA}?"
_DATE_RE = re.compile(
    rf"^(?:{_DATE_PREFIX}*"
    rf"(?:{_CENTURY}(?:\s*-\s*{_CENTURY})?"
    rf"|\d{{1,4}}\??{_ERA}?\s*-\s*\d{{0,4}}\??{_ERA}?"
    rf"|-\s*\d{{1,4}}\??{_ERA}?"
    rf"|{_DATE_PREFIX}\d{{1,4}}\??{_ERA}?"
    rf"|1\d{{3}}\??|20\d{{2}}\??))$",
    re.I,
)

# Generational suffixes appended to the end of the normalized personal name.
_SUFFIX_RE = re.compile(r"^(?:Jr\.?|Sr\.?|II|III|IV|V|VI|2nd|3rd)$", re.I)
_SUFFIX_WITH_PAREN_RE = re.compile(r"^(Jr\.?|Sr\.?|II|III|IV)\s+\(([^()]+)\)$", re.I)

# Honorifics that appear as LCNAF $c qualifiers or honorific-only given fields
# (e.g. "Oliphant, Mrs. (Margaret)" or "Wood, Henry, Mrs.").
_PREFIX_HONORIFICS = frozenset({
    "abbé", "admiral", "archbishop", "bishop", "brother", "capt", "capt.",
    "captain", "cardinal", "col.", "colonel", "dame", "dr", "dr.", "father",
    "gen.", "general", "lady", "lieutenant", "lord", "lt.", "madame", "maj.",
    "major", "miss", "mlle", "mlle.", "mme", "mme.", "monsieur", "mother",
    "mr", "mr.", "mrs", "mrs.", "ms", "ms.", "pope", "prof", "prof.", "rev",
    "rev.", "saint", "sir", "sister", "st.",
})

_PEERAGE_RANK_RE = re.compile(
    r"^(?:Baron|Baroness|Viscount|Viscountess|Earl|Countess|Count|Duke|Duchess|"
    r"Marquis|Marquess|Marchioness|graf|gräfin|comte|comtesse|duc|duchesse|"
    r"marquis|marquise|vicomte|vicomtesse|freiherr|freifrau|baron|baronne|"
    r"princesse|prince|kniaz|ritter|condesa|conde|marchese|contessa|lord|lady)"
    r"(?:\s+(?:of|de|d'|von|zu|della|di|des|du).*)?$",
    re.I,
)

# Territorial peerage ranks that bind to the leading title word:
# e.g. "Chesterfield, Philip Dormer Stanhope, Earl of" -> "..., Earl of Chesterfield".
_NOBLE_PREP_END_RE = re.compile(r"\b(?:of|de|von|zu|di|du|des)$|d'$", re.I)

# Non-inverted medieval/classical forename + toponym/epithet headings:
# e.g. "Leonardo, da Vinci", "Thomas, à Kempis", "Pliny, the Elder", "Augustine, of Hippo".
_NON_INVERT_TOPONYM_RE = re.compile(
    r"^(?:da|de|di|du|à|of|the|van|von|el|al|ibn|ben)\s+[A-ZÀ-Ý]"
)

# Non-inverted sovereign, papal, and saint headings:
# e.g. "Victoria, Queen of Great Britain", "Marcus Aurelius, Emperor of Rome".
_NON_INVERT_TITLE_RE = re.compile(
    r"^(?:King\s+of|Queen\s+of|Emperor|Empress|Prince\s+of|Princess\s+of|"
    r"Duke\s+of|Duchess\s+of|Archduke|Grand\s+Duke|Elector|Pope|Saint|"
    r"consort\s+of|count\s+of)",
    re.I,
)

# Parenthetical LCNAF qualifiers that add cataloging noise rather than a name.
_NOISY_PAREN_RE = re.compile(
    r"^(?:House name|Firm|Illustrator|Artist|Translator|Editor|Writer|Author.*|"
    r"magazine|Publisher|Compiler|Photographer|Engraver|Composer|Printer|"
    r"Pseud\.?.*|Pen name|Collective pseudonym|Joint pseudonym)$",
    re.I,
)

_CORPORATE_PREFIX_RE = re.compile(
    r"^(?:United States|Great Britain|England|France|Germany|Canada|Australia|"
    r"Pennsylvania|New York|Massachusetts|California|Virginia|Brazil|"
    r"Catholic Church|Church of England|Daughters of|International|"
    r"Arlington Co\.)\."
)

_CORPORATE_WORD_RE = re.compile(
    r"\b(?:Company|Co\.|Inc\.|Ltd\.|Brothers|Society|Association|University|"
    r"College|Committee|Department|Bureau|Commission|Museum|Library|Institute|"
    r"Academy|Council|Conference|Convention|Club|League|Board|Railroad|"
    r"Rail-Way|Exhibition|Exposição|Trust|Corporation|Hospital|Foundation|"
    r"Project Gutenberg|Army|Navy|Parliament|Congress|Assembly)\b",
    re.I,
)

_TRAILING_NOISY_CORP_PAREN_RE = re.compile(r"\s*\((?:Firm|House name|magazine)\)$", re.I)


def _split_top_level_commas(value):
    parts, buf, depth = [], [], 0
    for ch in value:
        if ch == "(":
            depth += 1
            buf.append(ch)
        elif ch == ")":
            depth = max(0, depth - 1)
            buf.append(ch)
        elif ch == "," and depth == 0:
            part = "".join(buf).strip()
            if part:
                parts.append(part)
            buf = []
        else:
            buf.append(ch)
    tail = "".join(buf).strip()
    if tail:
        parts.append(tail)
    return parts


def _is_corporate(parts):
    if _CORPORATE_PREFIX_RE.search(parts[0]):
        return True
    if _CORPORATE_WORD_RE.search(", ".join(parts)):
        return True
    if "&" in parts[0] or " and " in parts[0].lower():
        return True
    return bool(re.search(r"\([^)]*,\s*[^)]*\)", parts[0]))


def _is_verified_expansion(short, inside):
    short_words = fold(short).split()
    full_words = fold(inside).split()
    if not short_words or len(short_words) != len(full_words) or short_words == full_words:
        return False
    return all(
        a == b
        or b.startswith(a)
        or (a[0] == b[0] and len(a) <= 4 and len(a) < len(b) and set(a).issubset(set(b)))
        for a, b in zip(short_words, full_words)
    )


def _clean_given_parenthetical(given):
    if "(" not in given:
        return given
    match = re.match(r"^([^()]+?)\s*\((.+)\)$", given)
    if not match:
        return given
    short, inside = match.group(1).strip(), match.group(2).strip()
    if _NOISY_PAREN_RE.fullmatch(inside):
        return short
    if _is_verified_expansion(short, inside):
        return short
    # Promote the real name when the short form is only an honorific
    # (e.g. "Oliphant, Mrs. (Margaret)" -> "Margaret Oliphant").
    words = short.split()
    first = words[0].lower() if words else ""
    honorific_only = short.lower() in _PREFIX_HONORIFICS or (
        first in _PREFIX_HONORIFICS
        and len(words) <= 2
        and words[-1].lower() in ({"de", "von", "van", "d'"} | _PREFIX_HONORIFICS)
    )
    if honorific_only and not re.search(r"\d|:", inside):
        if short.lower().endswith(" de"):
            return f"{inside} de"
        return inside
    return given


def normalize_author(raw):
    """Normalize one Project Gutenberg LCNAF author heading into display order."""
    text = clean_whitespace(_ROLE_RE.sub("", raw))
    if not text:
        return ""
    parts = _split_top_level_commas(text)
    while len(parts) > 1 and _DATE_RE.fullmatch(parts[-1]):
        parts.pop()
    if not parts:
        return ""

    if len(parts) == 1:
        cleaned = re.sub(
            r"\s*\(([^()]+)\)$",
            lambda m: "" if _NOISY_PAREN_RE.fullmatch(m.group(1).strip()) else m.group(0),
            parts[0],
        )
        return clean_whitespace(cleaned)

    if _is_corporate(parts):
        return clean_whitespace(_TRAILING_NOISY_CORP_PAREN_RE.sub("", ", ".join(parts)))

    if _NON_INVERT_TOPONYM_RE.search(parts[1]):
        return clean_whitespace(f"{parts[0]} {parts[1]}")

    if _NON_INVERT_TITLE_RE.search(parts[1]):
        if parts[1].lower() == "saint":
            return clean_whitespace(f"Saint {parts[0]}")
        return clean_whitespace(f"{parts[0]}, {parts[1]}")

    family = parts[0]
    given = _clean_given_parenthetical(parts[1])
    qualifiers = []
    for qual in parts[2:]:
        match = _SUFFIX_WITH_PAREN_RE.match(qual)
        qualifiers.append(match.group(1) if match else qual)

    prefixes, suffixes, peerage_ranks = [], [], []
    for qual in qualifiers:
        if _SUFFIX_RE.fullmatch(qual):
            suffixes.append(qual)
        elif qual.lower() in _PREFIX_HONORIFICS or qual.lower().rstrip(".") in _PREFIX_HONORIFICS:
            prefixes.append(qual)
        elif _PEERAGE_RANK_RE.fullmatch(qual):
            peerage_ranks.append(qual)

    given_words = fold(given).split()
    family_words = fold(family).split()
    dup_peerage = (
        bool(peerage_ranks)
        and len(given_words) > len(family_words)
        and given_words[-len(family_words):] == family_words
    )

    if dup_peerage:
        base_name = given
    elif peerage_ranks and _NOBLE_PREP_END_RE.search(peerage_ranks[0]):
        rank = peerage_ranks[0]
        sep = "" if rank.endswith("'") else " "
        base_name = f"{given}, {rank}{sep}{family}"
    else:
        base_name = f"{given} {family}".strip()

    # Drop honorifics (matching Standard Ebooks style) except "Mrs." on married
    # pen names such as "Wood, Henry, Mrs." -> "Mrs. Henry Wood".
    if any(p.lower().rstrip(".") == "mrs" for p in prefixes):
        base_name = f"Mrs. {base_name}"
    if suffixes:
        base_name = f"{base_name} {' '.join(suffixes)}"
    return clean_whitespace(base_name)


def normalize_authors(credits):
    """Filter secondary roles and normalize Gutenberg credits into display names."""
    parsed = [
        (credit, match.group(1) if (match := _ROLE_RE.search(credit)) else None)
        for credit in credits
        if credit and credit.strip()
    ]
    primaries = [credit for credit, role in parsed if role is None]
    if primaries:
        selected = primaries
    else:
        non_visual = [credit for credit, role in parsed if role not in _VISUAL_ROLES]
        selected = non_visual if non_visual else [credit for credit, _ in parsed]

    normalized, seen = [], set()
    for credit in selected:
        name = normalize_author(credit)
        key = fold(name)
        if name and key not in seen:
            seen.add(key)
            normalized.append(name)
    return normalized


# --- Title / subtitle splitting ---

_HARD_WRAP_END_RE = re.compile(
    r"(?:\b(?:and|of|the|a|an|in|to|for|with|by|from|on|at|as|into|upon|"
    r"their|his|her|its|our|my|your|which|that|who|whose|under|over|"
    r"between|through|during|near|against|without|about)|,)$",
    re.I,
)

_LOWER_SUBTITLE_START_RE = re.compile(
    r"^(?:or\b|being\b|with\b|containing\b|a\b|an\b|the\b|translated\b|illustrated\b)"
)

_COLON_SPLIT_RE = re.compile(r"\s*:\s+")
_SEMI_CUE_SPLIT_RE = re.compile(r"\s*;\s+(?=(?:or\b|being\b|a\s+|an\s+|with\s+))", re.I)

_VOL_MARKER_RE = re.compile(
    r"\b(?:vol(?:ume)?s?\.?|part|book|no\.?|number|series|tome|issue|section|fasc\.?)"
    r"(?:\s+|(?<=\.))(?:[0-9]+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten|"
    r"first|second|third|fourth|fifth)\b"
    r"|\b(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)"
    r"\s+(?:series|volume|part|book|edition)\b"
    r"|\bsection\s+[A-Z](?:\s*(?:,|and|&|-)\s*[A-Z])*\b",
    re.I,
)

_PURE_VOL_RE = re.compile(
    r"^(?:(?:vol(?:ume)?s?\.?|part|book|no\.?|number|series|tome|issue|complete)"
    r"(?:\s+|(?<=\.))(?:[0-9]+|[ivxlcdm]+|one|two|three|four|five|first|second|third|fourth|fifth)\b.*"
    r"|(?:first|second|third|fourth|fifth|sixth)\s+(?:series|volume|part|book)\b.*"
    r"|section\s+[A-Z0-9](?:\s*(?:,|and|&|-)\s*[A-Z0-9])*\b"
    r"|\d{4}\s*-\s*\d{4}|\d{4})$",
    re.I,
)

_TRAILING_VOL_RE = re.compile(
    r"^(.*?)(?:\s*(?:—|--|-|\.|,)\s*)"
    r"((?:vol(?:ume)?s?\.?|part|book|no\.?|series|tome)"
    r"(?:\s+|(?<=\.))(?:[0-9]+|[ivxlcdm]+)\b(?:\s*(?:of\s+\d+|\(of\s+\d+\)|,\s*part\s+\w+))?)$",
    re.I,
)


def _is_hard_wrap(lines):
    if len(lines) < 2:
        return False
    first, second = lines[0], lines[1]
    if _HARD_WRAP_END_RE.search(first):
        return True
    if second and second[0].islower() and not _LOWER_SUBTITLE_START_RE.match(second):
        return True
    return len(lines) >= 3 and len(first) > 45 and first[-1] not in ".:;?!" and bool(_HARD_WRAP_END_RE.search(second))


def _capitalize_leading(subtitle):
    if subtitle and subtitle[0].islower():
        return subtitle[0].upper() + subtitle[1:]
    return subtitle


def split_title(raw_title):
    """Split a raw Project Gutenberg CSV title into ``(title, subtitle)``.

    Preserves multi-volume/part qualifiers on the main title so volumes of the
    same work stay distinguishable whenever a screen renders only ``title``.
    """
    cleaned_raw = "".join(ch for ch in raw_title if unicodedata.category(ch) != "Cf")
    flat = " ".join(cleaned_raw.split())
    if not flat:
        return "", ""

    lines = [" ".join(line.split()) for line in cleaned_raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")]
    lines = [line for line in lines if line]

    title, subtitle = "", ""
    if len(lines) >= 2 and not _is_hard_wrap(lines):
        title = lines[0].rstrip(":;").strip()
        subtitle = " ".join(lines[1:])
    else:
        candidates = [m for m in (_COLON_SPLIT_RE.search(flat), _SEMI_CUE_SPLIT_RE.search(flat)) if m]
        if not candidates:
            return flat, ""
        split = min(candidates, key=lambda m: m.start())
        title = flat[:split.start()].strip()
        subtitle = flat[split.end():].strip()

    if not title or not subtitle:
        return flat, ""

    # Never hide a pure volume/series/section qualifier inside the subtitle.
    if _PURE_VOL_RE.fullmatch(subtitle):
        return flat, ""

    # Preserve distinguishing volume/part markers on the main title, even when
    # the title already carries a coarser marker (e.g. "Volume I" + "Part 1").
    title_markers = {fold(m.group(0)) for m in _VOL_MARKER_RE.finditer(title)}
    trailing = _TRAILING_VOL_RE.fullmatch(subtitle)
    if trailing and trailing.group(1).strip():
        volume = trailing.group(2).strip()
        if fold(volume) not in title_markers:
            body = trailing.group(1).strip().rstrip(".,;:-— ")
            if body:
                if all(fold(m.group(0)) in title_markers for m in _VOL_MARKER_RE.finditer(body)):
                    return f"{title}, {volume}", _capitalize_leading(body)
                return flat, ""
    if any(fold(m.group(0)) not in title_markers for m in _VOL_MARKER_RE.finditer(subtitle)):
        return flat, ""

    return title, _capitalize_leading(subtitle)
