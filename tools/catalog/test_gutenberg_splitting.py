import unittest

from gutenberg_splitting import normalize_author, normalize_authors, split_title


class GutenbergAuthorNormalizationTest(unittest.TestCase):
    def test_standard_personal_names_and_dates(self):
        self.assertEqual(normalize_author("Austen, Jane, 1775-1817"), "Jane Austen")
        self.assertEqual(normalize_author("Doyle, Arthur Conan, 1859-1930"), "Arthur Conan Doyle")
        self.assertEqual(normalize_author("Marín, Alex"), "Alex Marín")
        self.assertEqual(normalize_author("Bush, George W. (George Walker), 1946-"), "George W. Bush")
        self.assertEqual(normalize_author("Bushby, Mrs. (Anna S.), -1875"), "Anna S. Bushby")

    def test_ancient_bce_and_active_dates_and_bidi_marks(self):
        self.assertEqual(normalize_author("Homer, 751? BCE-651? BCE"), "Homer")
        self.assertEqual(normalize_author("Plato, 428? BCE-348? BCE"), "Plato")
        self.assertEqual(normalize_author("Plutarch, 46-120?"), "Plutarch")
        self.assertEqual(normalize_author("Cicero, Marcus Tullius, 107 BCE-44 BCE"), "Marcus Tullius Cicero")
        self.assertEqual(normalize_author("Andrews, Henry Cranke, active 1799-1828"), "Henry Cranke Andrews")
        self.assertEqual(normalize_author("Hay, Gilbert,\u200f \u200eSir,\u200f active 1456 [Translator]"), "Gilbert Hay")

    def test_parenthetical_expansions_and_disambiguators(self):
        self.assertEqual(normalize_author("Fitzgerald, F. Scott (Francis Scott), 1896-1940"), "F. Scott Fitzgerald")
        self.assertEqual(normalize_author("Wells, H. G. (Herbert George), 1866-1946"), "H. G. Wells")
        self.assertEqual(normalize_author("Carter, Nicholas (House name)"), "Nicholas Carter")
        self.assertEqual(normalize_author("Chatto & Windus (Firm)"), "Chatto & Windus")
        self.assertEqual(normalize_author("Oliphant, Mrs. (Margaret), 1828-1897"), "Margaret Oliphant")
        self.assertEqual(normalize_author("Staël, Madame de (Anne-Louise-Germaine), 1766-1817"),
                         "Anne-Louise-Germaine de Staël")
        self.assertEqual(normalize_author("H. D. (Hilda Doolittle)"), "H. D. (Hilda Doolittle)")
        # Conflicting or extra-word parentheticals are preserved so distinct people never merge.
        self.assertEqual(normalize_author("Fitzgerald, F. Scott (Francis Sean)"),
                         "F. Scott (Francis Sean) Fitzgerald")
        self.assertEqual(normalize_author("Fitzgerald, F. Scott (George Scott)"),
                         "F. Scott (George Scott) Fitzgerald")
        self.assertEqual(normalize_author("Fitzgerald, F. Scott (Francis John Scott)"),
                         "F. Scott (Francis John Scott) Fitzgerald")

    def test_peerage_honorifics_and_generational_suffixes(self):
        self.assertEqual(normalize_author("Alger, Horatio, Jr., 1832-1899"), "Horatio Alger Jr.")
        self.assertEqual(normalize_author("Campbell, John W., Jr. (John Wood), 1910-1971"), "John W. Campbell Jr.")
        self.assertEqual(normalize_author("Lytton, Edward Bulwer Lytton, Baron, 1803-1873"), "Edward Bulwer Lytton")
        self.assertEqual(normalize_author("Tennyson, Alfred Tennyson, Baron, 1809-1892"), "Alfred Tennyson")
        self.assertEqual(normalize_author("Orczy, Emmuska Orczy, Baroness, 1865-1947"), "Emmuska Orczy")
        self.assertEqual(normalize_author("Tolstoy, Leo, graf, 1828-1910"), "Leo Tolstoy")
        self.assertEqual(normalize_author("Burton, Richard Francis, Sir, 1821-1890"), "Richard Francis Burton")
        self.assertEqual(normalize_author("Wood, Henry, Mrs., 1814-1887"), "Mrs. Henry Wood")
        self.assertEqual(normalize_author("Disraeli, Benjamin, Earl of Beaconsfield, 1804-1881"), "Benjamin Disraeli")
        self.assertEqual(normalize_author("Chesterfield, Philip Dormer Stanhope, Earl of, 1694-1773"),
                         "Philip Dormer Stanhope, Earl of Chesterfield")
        self.assertEqual(normalize_author("Saint-Simon, Louis de Rouvroy, duc de, 1675-1755"),
                         "Louis de Rouvroy, duc de Saint-Simon")

    def test_medieval_classical_and_corporate_headings_are_not_inverted(self):
        self.assertEqual(normalize_author("Leonardo, da Vinci, 1452-1519"), "Leonardo da Vinci")
        self.assertEqual(normalize_author("Thomas, à Kempis, 1380-1471"), "Thomas à Kempis")
        self.assertEqual(normalize_author("Chrétien, de Troyes, active 12th century"), "Chrétien de Troyes")
        self.assertEqual(normalize_author("Pliny, the Elder, 24?-79"), "Pliny the Elder")
        self.assertEqual(normalize_author("Augustine, of Hippo, Saint, 354-430"), "Augustine of Hippo")
        self.assertEqual(normalize_author("Victoria, Queen of Great Britain, 1819-1901"),
                         "Victoria, Queen of Great Britain")
        self.assertEqual(normalize_author("Trinity College (Randolph County, N.C.)"),
                         "Trinity College (Randolph County, N.C.)")
        self.assertEqual(normalize_author("Sears, Roebuck and Company"), "Sears, Roebuck and Company")
        self.assertEqual(normalize_author("United States. Army. Armored Division, 4th"),
                         "United States. Army. Armored Division, 4th")
        self.assertEqual(normalize_author("Anonymous"), "Anonymous")
        self.assertEqual(normalize_author("Various"), "Various")

    def test_role_filtering_and_fallbacks(self):
        self.assertEqual(
            normalize_authors([
                "Milne, A. A. (Alan Alexander), 1882-1956",
                "Shepard, Ernest H. (Ernest Howard), 1879-1976 [Illustrator]",
            ]),
            ["A. A. Milne"],
        )
        # Role-only books prefer non-visual roles over illustrators.
        self.assertEqual(
            normalize_authors([
                "Rudd, John, LL. D. [Editor]",
                "Brock, C. E. (Charles Edmund), 1870-1938 [Illustrator]",
            ]),
            ["John Rudd"],
        )
        # Illustrator-only books still preserve a credit rather than going blank.
        self.assertEqual(
            normalize_authors(["Brock, C. E. (Charles Edmund), 1870-1938 [Illustrator]"]),
            ["C. E. Brock"],
        )
        # Deduplicates identical folded credits while preserving order.
        self.assertEqual(
            normalize_authors(["Austen, Jane, 1775-1817", "Austen, Jane"]),
            ["Jane Austen"],
        )
        self.assertEqual(normalize_authors([]), [])


class GutenbergTitleSplittingTest(unittest.TestCase):
    def test_multiline_titles_and_hard_wrap_guard(self):
        self.assertEqual(
            split_title("A Little Princess\r\nBeing the whole story of Sara Crewe"),
            ("A Little Princess", "Being the whole story of Sara Crewe"),
        )
        self.assertEqual(
            split_title("The Bible in Spain\nOr, the Journeys of an Englishman"),
            ("The Bible in Spain", "Or, the Journeys of an Englishman"),
        )
        # Hard-wrapped line ending in a dangling preposition/conjunction stays intact.
        self.assertEqual(
            split_title("Ten Reasons Proposed to His Adversaries for Disputation in the Name\r\nof the Faith"),
            ("Ten Reasons Proposed to His Adversaries for Disputation in the Name of the Faith", ""),
        )
        self.assertEqual(
            split_title("A Brief Memoir with Portions of the Diary,\nof Eliza Southall"),
            ("A Brief Memoir with Portions of the Diary, of Eliza Southall", ""),
        )

    def test_colon_and_semicolon_subtitle_rules(self):
        self.assertEqual(split_title("Ivanhoe: A Romance"), ("Ivanhoe", "A Romance"))
        self.assertEqual(split_title("Flatland: A Romance of Many Dimensions"),
                         ("Flatland", "A Romance of Many Dimensions"))
        self.assertEqual(split_title("Moby-Dick; or, The Whale"), ("Moby-Dick", "Or, The Whale"))
        self.assertEqual(split_title("Frankenstein; or, The modern Prometheus"),
                         ("Frankenstein", "Or, The modern Prometheus"))
        self.assertEqual(split_title("A Christmas Carol in Prose; Being a Ghost Story of Christmas"),
                         ("A Christmas Carol in Prose", "Being a Ghost Story of Christmas"))
        self.assertEqual(split_title("The Last of the Mohicans; A narrative of 1757"),
                         ("The Last of the Mohicans", "A narrative of 1757"))
        # Colon without trailing space (times, verse references) stays intact.
        self.assertEqual(split_title("Europe After 8:15"), ("Europe After 8:15", ""))
        # Multi-work semicolons stay intact.
        self.assertEqual(split_title("From the Earth to the moon; and, round the moon"),
                         ("From the Earth to the moon; and, round the moon", ""))
        self.assertEqual(split_title("A Florentine Tragedy; La Sainte Courtisane"),
                         ("A Florentine Tragedy; La Sainte Courtisane", ""))

    def test_volume_and_series_guards(self):
        # Pure volume/series/section subtitles stay attached to title.
        self.assertEqual(split_title("Le Morte d'Arthur: Volume 1"), ("Le Morte d'Arthur: Volume 1", ""))
        self.assertEqual(split_title("Plays : First Series"), ("Plays : First Series", ""))
        self.assertEqual(split_title("The Gutenberg Webster's Unabridged Dictionary: Section A and B"),
                         ("The Gutenberg Webster's Unabridged Dictionary: Section A and B", ""))
        # Trailing volume markers lift cleanly onto the main title.
        self.assertEqual(
            split_title("The Marble Faun; Or, The Romance of Monte Beni - Volume 1"),
            ("The Marble Faun, Volume 1", "Or, The Romance of Monte Beni"),
        )
        self.assertEqual(
            split_title("The Gaming Table: Its Votaries and Victims. Volume 1 (of 2)"),
            ("The Gaming Table, Volume 1 (of 2)", "Its Votaries and Victims"),
        )
        self.assertEqual(
            split_title("Uarda : a Romance of Ancient Egypt — Volume 01"),
            ("Uarda, Volume 01", "A Romance of Ancient Egypt"),
        )
        # Embedded unliftable volumes refuse to split rather than hiding volume identity.
        self.assertEqual(
            split_title("Mark Twain: A Biography. Volume I, Part 1: 1835-1866"),
            ("Mark Twain: A Biography. Volume I, Part 1: 1835-1866", ""),
        )
        # Additional part/volume markers in the subtitle are checked even when title has one.
        self.assertEqual(
            split_title("The Works, Volume I: A Biography, Part 1"),
            ("The Works, Volume I, Part 1", "A Biography"),
        )
        self.assertEqual(
            split_title("The Works, Volume I: A Biography, Part 2"),
            ("The Works, Volume I, Part 2", "A Biography"),
        )
        self.assertEqual(
            split_title("Slave Narratives, Part 1: A Folk History, Volume II, Arkansas Narratives"),
            ("Slave Narratives, Part 1: A Folk History, Volume II, Arkansas Narratives", ""),
        )
        # Duplicate marker already on title does not prevent clean splitting.
        self.assertEqual(
            split_title("A Sportsman's Sketches, Volume 2\r\nWorks of Ivan Turgenev, Volume 2"),
            ("A Sportsman's Sketches, Volume 2", "Works of Ivan Turgenev, Volume 2"),
        )
        # Ordinary words starting with marker prefixes must not block subtitle splitting.
        self.assertEqual(split_title("Memoirs: Parting Words"), ("Memoirs", "Parting Words"))
        self.assertEqual(split_title("Memoirs: Book Club Memories"), ("Memoirs", "Book Club Memories"))
        self.assertEqual(
            split_title("The Social Cancer: A Complete English Version of Noli Me Tangere"),
            ("The Social Cancer", "A Complete English Version of Noli Me Tangere"),
        )
        self.assertEqual(
            split_title("My diary in Serbia: April 1, 1915-Nov. 1, 1915"),
            ("My diary in Serbia", "April 1, 1915-Nov. 1, 1915"),
        )
        self.assertEqual(split_title("   "), ("", ""))


if __name__ == "__main__":
    unittest.main()
