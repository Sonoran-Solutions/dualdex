# Community Integration Manifests (schema v1)

A community manifest is one JSON file that describes a ROM hack to DualDex. Hack authors can publish it next to a release, and players import it from **Settings → Community Profiles**. It needs no DualDex release and no pull request.

It supplies **manual reference only**: level caps, notes, links and a declared mechanics family. It never contains game data, code or memory addresses.

## What a manifest can and cannot do

A ROM matched by a community manifest always has the status `COMMUNITY_UNVERIFIED`, even when its SHA-256 matches exactly.

| | Community profile | Built-in verified profile |
|---|---|---|
| Emulation, saves and states | Yes | Yes |
| Level caps, notes and links in **Docs** | Yes | Profile-specific |
| Live party, map or battle reads | **Never** | When proven for that exact ROM |
| Smart Fast-Forward menu detection | No (it scans memory) | Yes |
| Damage numbers | No | Within the profile's proven scope |

- **The ceiling is enforced twice.** The schema has no field for trust, and `RuntimeRomTrust` separately refuses live memory for any community profile, whatever its other values are.
- **Built-in profiles win.** An exact built-in hash match is always used. A community exact hash only takes priority over a built-in guess based on a file name or header.
- **No damage numbers.** `calcFamily` selects the bundled species, move and type-category reference data. The calculator only produces numbers for exact-verified ROMs, and a manifest does not change that.
- **Nothing loads by itself.** Links open in the browser only when tapped, with the full address shown.

## Example

```json
{
  "schemaVersion": 1,
  "manifestId": "starlight-saga",
  "displayName": "Starlight Saga",
  "author": "Example Author",
  "version": "1.4.0",
  "description": "Manual companion notes for the Starlight Saga hack.",
  "sourceUrl": "https://example.com/starlight",
  "console": "gba",
  "detection": {
    "sha256": ["abababababababababababababababababababababababababababababababab"],
    "romCode": "BPEE",
    "headerKeywords": ["STARLIGHT SAGA"]
  },
  "capabilities": {
    "calcFamily": "expansion",
    "evPolicy": "disabled",
    "levelCaps": [
      { "milestone": "First Gym", "level": 15 },
      { "milestone": "Champion", "level": 80 }
    ],
    "notes": "EVs are removed.",
    "guideLinks": [
      { "label": "Level cap guide", "url": "https://example.com/starlight/caps" }
    ]
  }
}
```

## Fields

Unknown fields are rejected. Leave optional fields out instead of using `null` or an empty value.

| Field | Required | Rule |
|---|---|---|
| `schemaVersion` | Yes | `1` |
| `manifestId` | Yes | 2–48 characters of `a-z 0-9 _ -`, starting with a letter or digit. Built-in ids and anything starting with `vanilla` are reserved. |
| `displayName` | Yes | Up to 64 characters. It must not match or imitate a built-in profile name, including with look-alike letters or added marks such as ™ or Ⓡ. |
| `author` | Yes | Up to 64 characters |
| `version` | Yes | Up to 32 characters of `A-Z a-z 0-9 . _ + -` |
| `description` | Yes | Up to 500 characters |
| `sourceUrl` | No | An `https://` address |
| `console` | Yes | `gba`, `gb`, `gbc` or `nds` (DualDex cannot run `nds` ROMs yet) |
| `detection` | Yes | At least one usable rule; see below |
| `capabilities.calcFamily` | Yes | `vanilla_gen3`, `cfru`, `expansion`, `gen12`, `gen45` or `none` |
| `capabilities.evPolicy` | No | `standard` or `disabled` |
| `capabilities.levelCaps` | No | Up to 64 `{milestone, level}` entries. Levels are 1–100 and strictly increase; milestones are unique. |
| `capabilities.notes` | No | Up to 2000 characters on one line |
| `capabilities.guideLinks` | No | Up to 16 `{label, url}` entries with `https://` addresses |

Text may use Latin, Greek, Cyrillic, Hebrew, Arabic, Devanagari, Thai, Japanese, Korean and Chinese characters, common punctuation and emoji. Everything else is rejected, including control characters, line breaks, and invisible, joining and direction-changing characters. The exact ranges are listed in both validators, so the result does not depend on a Unicode version. That also rules out the hidden variation selector some keyboards add after symbols such as ❤. Web addresses need a domain name and cannot contain a user name, port or spaces. The file must be strict UTF-8 JSON of at most 256 KiB, nested at most 16 levels, with no comments or repeated keys.

### Detection

- **`sha256`** (up to 16) is the most reliable rule: the lowercase SHA-256 of the exact ROM. Hashes owned by a built-in profile are rejected.
- **`headerKeywords`** (up to 8) match the original file name, without its extension, and, on GBA, the ROM header title. Renaming a game in the library does not change the match, and when a storage app does not report the file name only the header is compared. Each needs 4–32 characters and must be specific to the hack. Game codes, built-in profile names, and anything made only of official game names, countries, regions, languages, revisions, edition words, dump tags or file formats (`Pokemon USA`, `North America`, `El Salvador`, `Deutsch`, `Rev 1`, `No-Intro`, `USA.gba`) are rejected. Joining them with common connecting words such as `and`, `&`, `y`, `e`, `o`, `og` or `Ed.` does not help, so `Pokemon Red e Blue` and `Emerald JP Ed. Alpha` are rejected too. Neither does changing the spacing: `USAundEU` is judged exactly as `USA und EU`, and `&` exactly as `and`. Some combinations are still missed, mostly a two-letter code joined to something other than a country, region or language, such as `US or Beta`, or to `World`, as in `JP or World`. When the same letters also spell an ordinary word, the check may go either way: `Used Emerald` is accepted, and so is `US Ed. Emerald`, but `Pokemon Used Emerald` is rejected. Passing this check does not prove that a keyword is unique, so add the `sha256` when you can.
- **`romCode`** (GBA only) narrows the keyword match to one game code. Used alone it must be a code of your own: retail codes such as `BPEE` or `BPRE` are shared by every hack of that game, so they also need a `sha256` or a keyword.

## Check a manifest before publishing

From a DualDex checkout, with Python 3 and no other packages:

```bash
python3 tools/ci/validate_community_manifest.py my-hack.json
```

It applies the same rules as the app and prints each problem with its error code. For a valid file it prints the SHA-256 digest, whose first 12 characters the app shows after import. The digest ignores formatting and key order. The exit status is 0 when every file is valid, 1 when any is not, and 2 when the built-in profiles cannot be loaded.

## In the app

- Up to 64 manifests can be installed. To update one, remove the old version and import the new one.
- Two installed manifests cannot claim the same ROM hash.
- Importing, enabling or removing a manifest applies the next time the ROM is opened. It never changes ROMs or saves.
- Every manifest is checked again when DualDex starts. If a later release adds a built-in profile for the same ROM, the manifest is listed as no longer valid and is not used.
- **Copy Diagnostics** includes only the manifest id and `COMMUNITY_UNVERIFIED`, not the author's text or any file path.

## Maintaining the validators

`CommunityManifestValidator.kt` (with `CommunityTextPolicy.kt`) and `validate_community_manifest.py` implement the same rules. Both are tested against [`manifest_vectors.json`](../app/src/test/resources/community/manifest_vectors.json), so add a vector with every rule change. The character, look-alike, generic-word and geographic-name tables in `CommunityTextPolicy.kt` have identical copies in the Python script, and its tests compare them.
