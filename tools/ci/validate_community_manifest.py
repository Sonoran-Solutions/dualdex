#!/usr/bin/env python3
"""Validate DualDex Community Integration Manifests (schema v1).

Usage: validate_community_manifest.py [--profiles-dir DIR] MANIFEST.json [...]

Mirrors every rule and error code of
app/src/main/java/com/dualdex/community/CommunityManifestValidator.kt. Both are tested against
app/src/test/resources/community/manifest_vectors.json; change them together.
See docs/COMMUNITY_MANIFESTS.md. Standard library only.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import unicodedata
from pathlib import Path
from typing import NamedTuple

SCHEMA_VERSION = 1
MAX_BYTES = 256 * 1024
MAX_DEPTH = 16
MAX_SHA256 = 16
MAX_KEYWORDS = 8
MAX_LEVEL_CAPS = 64
MAX_GUIDE_LINKS = 16
MAX_NUMBER_CHARS = 32
MAX_URL = 512

MANIFEST_ID = re.compile(r"[a-z0-9][a-z0-9_-]{1,47}")
SHA256 = re.compile(r"[0-9a-f]{64}")
ROM_CODE = re.compile(r"[A-Z0-9]{4}")
VERSION = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,31}")
KEYWORD = re.compile(r"[A-Za-z0-9][A-Za-z0-9 &'._-]{2,31}")
GAME_CODE_LIKE = re.compile(r"[AB][A-Z0-9]{2}[A-Z]")
HTTPS_URL = re.compile(
    r"https://(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z][A-Za-z0-9-]{1,62}"
    r"(?:/[A-Za-z0-9._~!$&'()*+,;=:@%/?#-]*)?"
)

ROOT_KEYS = {
    "schemaVersion", "manifestId", "displayName", "author", "version", "description",
    "sourceUrl", "console", "detection", "capabilities",
}
DETECTION_KEYS = {"sha256", "romCode", "headerKeywords"}
CAPABILITY_KEYS = {"calcFamily", "evPolicy", "levelCaps", "notes", "guideLinks"}
LEVEL_CAP_KEYS = {"milestone", "level"}
GUIDE_LINK_KEYS = {"label", "url"}
CONSOLES = ("gba", "gb", "gbc", "nds")
CALC_FAMILIES = ("vanilla_gen3", "cfru", "expansion", "gen12", "gen45", "none")
EV_POLICIES = ("standard", "disabled")

FORBIDDEN_KEY_PARTS = ("verified", "offset", "memory", "trust", "address")
FORBIDDEN_KEYS = {
    "gameid", "gamedatapackid", "profileid", "status", "script", "scripts", "javascript", "js",
    "wasm", "native", "nativecode", "nativelib", "library", "dex", "bytecode", "executable",
    "exec", "eval", "payload", "code", "binary", "plugin",
}
VANILLA_ROM_CODE_PREFIXES = {"BPE", "BPR", "BPG", "AXV", "AXP"}
UNSUPPORTED_PROFILE_ID = "unsupported_rom"
# RomHackDetector.kt: extensions dropped before matching, and the shortest run-together match.
ROM_NAME_EXTENSIONS = {"gba", "agb", "bin", "gb", "sgb", "gbc", "nds", "zip", "7z", "rar", "gz"}
MIN_SUBSTRING_KEYWORD = 6
# The shortest cut-off word recognized next to a geographic name.
MIN_CUT_WORD = 4
# The shortest one recognized next to a connector: "Descent" is not "des" and a cut-off "central".
MIN_JOINED_CUT_WORD = 5
# The shortest word that connectors join to any other. Shorter codes also occur inside ordinary words.
MIN_JOINED_WORD = 4
# The shortest word that "e" and words for "or" join to any other.
MIN_CODE_WORD = 3

DEFAULT_PROFILES_DIR = Path(__file__).resolve().parents[2] / "app/src/main/assets/profiles"


class ManifestError(NamedTuple):
    field: str
    code: str
    message: str


class RejectedJson(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


class BuiltIn(NamedTuple):
    id: str
    name: str
    keywords: tuple[str, ...]
    sha256: tuple[str, ...]


# The tables down to ORDINARY_WORDS are identical copies of those in CommunityTextPolicy.kt. They are written out
# because the Unicode version differs between Python, the JDK and Android releases.

# Accepted code point ranges. Controls, formatting, fillers, joiners, variation selectors, private
# use and everything unlisted are refused.
ALLOWED_TEXT = """
    0020-007E 00A1-00AC 00AE-017F 01A0-01A1 01AF-01B0 01CD-01DC 01E6-01E7 01EA-01EB 0200-021B 0300-0331
    0386 0388-038A 038C 038E-03A1 03A3-03CE 0400-045F 0490-0493 049A-049B 04A2-04A3 04AE-04B1 04BA-04BB
    04D0-04E9 05B0-05BD 05BF 05C1-05C2 05D0-05EA 05F3-05F4 060C 061B 061F-063A 0640-0652 0660-066A
    0670-06D3 06D5 06F0-06F9 0900-097F 0E01-0E3A 0E3F-0E5B 1E00-1E99 1E9E 1EA0-1EF9 2010-2015 2018-2022
    2026 2030 2032-2033 2039-203C 2047-2049 20A0-20BF 2116 2122 2139 2160-216B 2170-217B 2190-21FF 2212
    221E 2248 2260 2264-2265 231A-231B 23E9-23F3 23F8-23FA 2460-24EA 25A0-27BF 2B05-2B07 2B1B-2B1C 2B50
    2B55 3001-3020 3030 3041-3096 3099-30FF 3105-312F 3131-3163 3165-318E 31F0-31FF 3400-4DB5 4E00-9FEF
    AC00-D7A3 F900-FA6D FF01-FF9F FFE0-FFE6 1F1E6-1F1FF 1F300-1F64F 1F680-1F6D4 1F90D-1F945 1F947-1F970
    20000-2A6D6
"""

# The accepted marks that draw nothing without a base character.
COMBINING_MARKS = """
    0300-0331 05B0-05BD 05BF 05C1-05C2 064B-0652 0670 0900-0903 093A-093C 093E-094F 0951-0957 0962-0963
    0E31 0E34-0E3A 0E47-0E4E 3099-309A
"""

# `letter:code points` that are easily read as that ASCII letter, after compatibility folding.
CONFUSABLES = """
    a:0410,0430,04D8,04D9,0391,03B1,039B,0040 b:0412,0432,042A,044A,042C,044C,0392,03B2,00DF,1E9E
    c:0421,0441,03C2,00A2 d:0110,0111,00D0,00F0 e:0415,0435,0404,0454,042D,044D,0395,03B5,03A3,20AC
    f:0492,0493 h:041D,043D,04A2,04A3,04BA,04BB,040B,045B,0402,0452,0126,0127,0397
    i:0406,0456,0399,03B9,0131 j:0408,0458 k:041A,043A,049A,049B,039A,03BA,0138
    l:0141,0142,007C,05D5,05DF,0627,0661,1175,00A3 m:041C,043C,039C
    n:041F,043F,0418,0438,039D,03B7,014A,014B,03C0
    o:041E,043E,04E8,04E9,039F,03BF,03C3,03B8,0398,00F8,00D8,25CB,25CF,25CE,25EF,2B55,3007,0E50,05E1,0647,0665,0966,110B
    p:0420,0440,03A1,03C1,00FE,00DE r:0413,0433,042F,044F,0490,0491 s:0405,0455,0024
    t:0422,0442,03A4,03C4,0166,0167 u:03C5,03BC,040F,045F v:03BD w:0428,0448,0429,0449,03C9
    x:0425,0445,03A7,03C7 y:0423,0443,04AE,04AF,04B0,04B1,03A5,03B3,00A5 z:0396,03B6
"""

# Trademark, service, registered and copyright marks, which NFKD may spell out (U+2122 as "TM").
DECORATIVE_MARKS = "2122 2120 00AE 00A9"

# Circled R and C, which can pass for the registered and copyright marks or for the letters themselves.
CIRCLED_MARKS = "24C7 24E1 24B8 24D2"

# Words of official titles, regions, languages, revisions, dump tags, formats and retail game codes.
GENERIC_WORDS = """
    pokemon version edition game boy advance color colour nintendo ds dsi switch online wii and red blue
    green yellow gold silver crystal ruby sapphire emerald fire leaf diamond pearl platinum heart soul
    black white usa us eur eu europe european jpn jp japan japanese nihongo world america american latin
    canada canadian mexico brazil brasil brazilian portugal portuguese portugues france french francais
    germany german deutsch deutschland austria switzerland spain spanish espana espanol castellano italy
    italian italia italiano uk england english british ireland netherlands dutch nederlands belgium sweden
    swedish svenska norway norwegian norsk denmark danish dansk finland finnish suomi scandinavia poland
    polish polski russia russian czech hungary hungarian greece greek turkey turkish israel hebrew arabic
    india indonesia thailand vietnam asia china chinese simplified traditional taiwan taiwanese hong kong
    hongkong korea korean australia australian new zealand north south east west central united states
    kingdom great britain mexican asian international global worldwide multilang region standard classic
    deluxe complete update updated remake remaster en fr de es it ja ko zh pt nl sv no da fi u j multi
    language languages translation translated retail official original rev reva revb revc revd revision ver
    v0 v1 v2 v3 v4 v5 v6 v7 v8 v9 0 1 2 3 4 5 6 7 8 9 alpha beta final demo proto prototype sample promo
    debug kiosk unl unlicensed bootleg pirate aftermarket homebrew virtual console rom roms romhack hack
    mod modded patch patched fix fixed clean trimmed untrimmed verified unverified dump good bad overdump
    intro nointro redump tosec goodtools goodgba goodgbx goodgbc goodgb goodnds gba agb gb sgb gbc cgb dmg
    gbx nds ndsi ntr bin zip rar 7z bpee bpej bped bpef bpei bpes bpre bprj bprd bprf bpri bprs bpge bpgj
    bpgd bpgf bpgi bpgs axve axvj axvd axvf axvi axvs axpe axpj axpd axpf axpi axps
    of the for in la el republic federation commonwealth democratic peoples people state union island
    islands africa african oceania americas indian scotland wales singapore malaysia philippines ukraine
    argentina chile colombia peru mandarin cantonese hindi thai pal ntsc ntscu ntscj
"""

# Comma-separated countries, territories and world regions: every ISO 3166-1 entry, with the names used in
# English, Spanish, French, German, Italian, Portuguese and Dutch, and common names in local languages.
GEOGRAPHIC_NAMES = """
    abkhazia, aegypten, aequatorialguinea, aethiopien, afeganistao, afganistan, afghanistan, africa,
    africa centrale, africa del nord, africa del sud, africa do norte, africa do sul, africa meridional,
    africa occidental, africa occidentale, africa ocidental, africa oriental, africa orientale, africa
    septentrional, africa subsaariana, africa subsahariana, afrika, afrique, afrique australe, afrique
    centrale, afrique de l est, afrique de l ouest, afrique du nord, afrique du sud, afrique
    occidentale, afrique orientale, afrique septentrionale, afrique subsaharienne, agypten, al iraq, al
    jazair, al maghrib, aland, aland islands, alandinseln, albania, albanie, albanien, alemanha,
    alemania, algeria, algerie, algerien, algerije, allemagne, altre isole americane del pacifico,
    america,
    america centrale, america del nord, america del norte, america del sud, america do norte, america do
    sul, america latina, america setentrional, american samoa, americas, americhe, amerika, amerikaans
    samoa, amerikaanse maagdeneilanden, amerikanisch samoa, amerikanische jungferninseln, amerikanische
    uberseeinseln, amerikanische ueberseeinseln, amerique, amerique centrale, amerique du nord, amerique
    du sud, amerique latine, amerique septentrionale, ameriques, andorra, andorre, angleterre, angola,
    anguila, anguilla, antarctica, antarctique, antarktis, antartida, antartide, antigua, antigua and
    barbuda, antigua e barbuda, antigua et barbuda, antigua und barbuda, antigua y barbuda, antilles,
    aomen, aotearoa, apac, aquatorialguinea, arab, arabia, arabia saudi, arabia saudita, arabie
    saoudite, argelia, argentina, argentine, argentinie, argentinien, armenia, armenie, armenien, aruba,
    ascension island, aserbaidschan, asia, asia centrale, asia del sud, asia meridional, asia
    occidental, asia occidentale, asia ocidental, asia oriental, asia orientale, asia pacific, asie,
    asie centrale, asie de l est, asie de l ouest, asie du sud, asie du sud est, asien, athiopien,
    australasia, australasie, australasien, australazie, australia, australie, australien, austria,
    autriche, azerbaidjan, azerbaigian, azerbaijan, azerbaijao, azerbaiyan, azerbaycan, azerbeidzjan,
    azie, azores, bahamas, bahrain, bahrein, balcanes, balcani, balcas, balgariya, balkan, balkans,
    baltic, baltic states, baltics, banglades, bangladesch, bangladesh, barbade, barbados, barbuda,
    barein, belarus, belgica, belgie, belgien, belgio, belgique, belgium, belice, belize, benelux,
    benin, bermuda, bermudas, bermudes, bharat, bhoutan, bhutan, bielarus, bielorrusia, bielorrussia,
    bielorusia, bielorussia, bielorussie, birma, birmania, birmanie, bissau, bolivarian, bolivia,
    bolivia plurinational state of, bolivie, bolivien, bonaire, bonaire sint eustatius and saba, bosna,
    bosna i hercegovina, bosnia, bosnia and herzegovina, bosnia e herzegovina, bosnia ed erzegovina,
    bosnia y herzegovina, bosnie en herzegovina, bosnie herzegovine, bosnien und herzegowina, botsuana,
    botswana, bouvet island, bouveteiland, bouvetinsel, brasil, brasile, brasilien, brazil, brazilie,
    bresil,
    britain,
    britische jungferninseln, british indian ocean territory, british isles, british virgin
    islands, brits indische oceaanterritorium, britse maagdeneilanden, brunei, brunei darussalam,
    bulgaria, bulgarie, bulgarien, bulgarije, bulgariya, bundesrepublik, bundesrepublik deutschland,
    burkina faso, burma, burquina faso, burundi, butan, butao, cabo verde, caicos islands, camaroes,
    cambodge, cambodia, cambodja, cambogia, camboja, camboya, cameroon, cameroun, camerun, canada,
    canary islands, cap vert, cape verde, capo verde, caraibes, caraibi, caraibi olandesi, caribbean,
    caribbean netherlands, caribe, caribe neerlandes, caribisch gebied, caribisch nederland, catar,
    caucasus, cayman islands, cazaquistao, cechia, centraal afrika, centraal afrikaanse republiek,
    centraal azie, central african republic, central america, central asia, central europe,
    centroamerica, cercano oriente, ceska republika, cesko, ceylon, chad, chade, channel islands,
    chequia, chile, chili, china, chine, chipre, choson, christmas island, christmaseiland, chypre, cn,
    ciad, cidade do vaticano, cile, cina, cipro, citta del vaticano, ciudad del vaticano, cocos, cocos
    keeling islands, cocoseilanden, colombia, colombie, comoras, comore, comoren, comores, comoros,
    confederation, congo, congo brazzaville, congo kinshasa, congo the democratic republic of the, cook
    islands, cookeilanden, cookinseln, corea, corea del nord, corea del norte, corea del sud, corea del
    sur, coree, coree du nord, coree du sud, coreia, coreia do norte, coreia do sul, costa d avorio,
    costa de marfil, costa do marfim, costa rica, cote d ivoire, crna gora, croacia, croatia, croatie,
    croazia, cuba, curacao, curazao, cymru, cyprus, czech republic, czechia, czechoslovakia, dach,
    daehan, daehan minguk, daenemark, dahomey, danemark, danimarca, danmark, denemarken, denmark,
    deutschland,
    dinamarca, djibouti, djibuti, dominica, dominicaanse republiek, dominican republic, dominikanische
    republik, dominique, dprk, dr congo, dschibuti, duitsland, east africa, east asia, east germany,
    east timor, eastern africa, eastern asia, eastern europe, eastern republic of uruguay, ecosse,
    ecuador, ee uu, eesti, egipto, egito, egitto, egypt, egypte, eire, el salvador, elfenbeinkueste,
    elfenbeinkuste, ellada, emea, emirados arabes unidos, emirate, emirates, emirati arabi uniti,
    emiratos arabes, emiratos arabes unidos, emirats arabes unis, engeland, england, equador, equateur,
    equatoriaal guinea, equatorial guinea, eritrea, eritreia, erythree, escandinavia, escocia,
    eslovaquia, eslovenia, espagne,
    espana,
    espanha, espanya, essuatini, estados, estados unidos, estados unidos
    da america, estados unidos de america, estland, estonia, estonie, estremo oriente, esuatini,
    eswatini, etat de la cite du vatican, etats unis, etats unis d amerique, ethiopia, ethiopie,
    etiopia, eu, eua, eurasia, europa, europa meridional, europa meridionale, europa occidental, europa
    occidentale, europa ocidental, europa oriental, europa orientale, europa septentrional, europa
    setentrional, europa settentrionale, europaeische union, europaische union, europe, europe de l est,
    europe de l ouest, europe du nord, europe du sud, european union, europese unie, extreme orient,
    extremo oriente, faeroe islands, faeroeer, faeroer, falkland islands, falkland islands malvinas,
    falklandeilanden, falklandinseln, falklands, far east, faroe islands, faroer, faroes, federal
    democratic republic of nepal, federal republic of germany, federal republic of nigeria, federal
    republic of somalia, federated states, federative republic of brazil, ferner osten, fidji, fidschi,
    figi, fiji, filipijnen, filipinas, filippine, finland, finlande, finlandia, finnland, fiyi, foroyar,
    franca, france, francia, frankreich, frankrijk, frans guyana, frans polynesie, franzoesisch guayana,
    franzoesisch polynesien, franzosisch guayana, franzosisch polynesien, french guiana, french
    polynesia, french southern territories, futuna, gabao, gabon, gabonese republic, gabun, gales,
    gambia, gambie, gana, georgia, georgia del sud e sandwich australi, georgie, georgien, germania,
    germany, ghana, giamaica, giappone, gibilterra, gibraltar, gibuti, giordania, gra bretanha, gran
    bretagna, gran bretana, granada, grand duchy, grande bretagne, great britain, grece, grecia, greece,
    greenland, grenada, grenade, grenadines, griechenland, griekenland, groenland, groenlandia,
    gronland, groot brittannie, grossbritannien, guadalupa, guadalupe, guadeloupe, guam, guatemala,
    guayana francesa, guernesey, guernsey, guiana, guiana francesa, guine, guine equatorial, guinea,
    guinea bisau, guinea bissau, guinea ecuatorial, guinea equatoriale, guinee, guinee equatoriale,
    guyana, guyana francese, guyane francaise, haiti, hanguk, hashemite, hayastan, heard and mcdonald
    islands, heard en mcdonaldeilanden, heard island and mcdonald islands, heard und mcdonaldinseln,
    hellas, hellenic, helvetia, herzegovina, hindustan, hispanoamerica, holanda, holland, hollande, holy
    see, holy see vatican city state, honduras, hong kong, hong kong rae da china, hong kong sar china,
    hongarije, hongkong sar van china, hongrie, horn of africa, hrvatska, hungary, hungria, iberia,
    iberian, iberian peninsula, iberoamerica, iceland, iemen, ierland, ijsland, ile bouvet, ile
    christmas, ile de man, ile norfolk, iles aland, iles caimans, iles cocos, iles cook, iles feroe,
    iles heard et macdonald, iles malouines, iles mariannes du nord, iles marshall, iles pitcairn, iles
    salomon, iles turques et caiques, iles vierges britanniques, iles vierges des etats unis, ilha
    bouvet, ilha christmas, ilha de man, ilha norfolk, ilhas aland, ilhas cayman, ilhas cocos, ilhas
    cook, ilhas faroe, ilhas georgia do sul e sandwich do sul, ilhas heard e mcdonald, ilhas malvinas,
    ilhas marianas do norte, ilhas marshall, ilhas menores distantes dos eua, ilhas pitcairn, ilhas
    salomao, ilhas turcas e caicos, ilhas virgens americanas, ilhas virgens britanicas, independent
    state of papua new guinea, independent state of samoa, india, indien, indochina, indonesia,
    indonesie, indonesien, inghilterra, inglaterra, irak, iran, iran islamic republic of, iraq, iraque,
    ireland, irland, irlanda, irlanda del nord, irlanda del norte, irlanda do norte, irlande, irlande du
    nord, isla bouvet, isla de man, isla de navidad, isla norfolk, islamic, islamic republic, island,
    islanda, islande, islandia, islas aland, islas caiman, islas cocos, islas cook, islas feroe, islas
    heard y mcdonald, islas malvinas, islas marianas del norte, islas marshall, islas menores alejadas
    de ee uu, islas pitcairn, islas salomon, islas turcas y caicos, islas virgenes britanicas, islas
    virgenes de ee uu, isle of man, isola bouvet, isola christmas, isola di man, isola norfolk, isole
    aland, isole cayman, isole cocos, isole cook, isole faer oer, isole falkland, isole heard e
    mcdonald, isole marianne settentrionali, isole marshall, isole pitcairn, isole salomone, isole turks
    e caicos, isole vergini americane, isole vergini britanniche, israel, israele, italia, italie,
    italien, italy, ivoorkust, ivory coast, jamaica, jamaika, jamaique, jan mayen, japan, japao, japon,
    jemen, jersey, jordan, jordania, jordanie, jordanien, joseon, kaaimaneilanden, kaapverdie,
    kaimaninseln, kalaallit nunaat, kambodscha, kameroen, kamerun, kampuchea, kanada, kap verde,
    karibik, karibische niederlande, kasachstan, katar, kazachstan, kazajistan, kazakhstan, kazakistan,
    keeling, kenia, kenya, kibris, kirghizistan, kirghizstan, kirgisistan, kirgizie, kirguistan,
    kiribati, koenigreich, koeweit, kokosinseln, kolumbien, komoren, kongo brazzaville, kongo kinshasa,
    konigreich, koninkrijk, korea, korea democratic people s republic of, korea republic of, kosova,
    kosove, kosovo, koweit, kr, kroatie, kroatien, kuba, kuwait, kyrgyz republic, kyrgyzstan, lao people s
    democratic republic, laos, latam, lateinamerika, latijns amerika, latin america, latinoamerica,
    latvia, latvija, lebanese republic, lebanon, lejano oriente, lesotho, lesoto, letland, letonia,
    lettland, lettonia, lettonie, letzebuerg, levant, liban, libano, libanon, liberia, libia, libie,
    libya, libye, libyen, liechtenstein, lietuva, litauen, lithuania, litouwen, lituania, lituanie,
    lubnan, lussemburgo, luxembourg, luxemburg, luxemburgo, macao, macao sar china, macau, macau rae da
    china, macau sar van china, macedoine du nord, macedonia, macedonia del nord, macedonia del norte,
    macedonia do norte, madagascar, madagaskar, madeira, maghreb, maghrib, magyarorszag, makedonija,
    malaisie, malasia, malaui, malawi, malaysia, maldivas, maldive, maldiven, maldives, malediven,
    maleisie, mali, malta, malte, maroc, marocco, marokko, marrocos, marruecos, marshall islands,
    marshalleilanden, marshallinseln, martinica, martinique, mauretanien, maurice, mauricia, mauricio,
    mauritania, mauritanie, mauritius, mayotte, mazedonien, medio oriente, mejico, melanesia, melanesie,
    melanesien, mena, messico, mexico, mexiko, mexique, mianmar, micronesia, micronesia federated states
    of, micronesian region, micronesie, micronesische regio, midden amerika, midden oosten, middle
    africa, middle east, middle eastern, mikronesien, mikronesisches inselgebiet, minor outlying
    islands, miquelon, misr, mittelamerika, mittlerer osten, mocambique, moldavia, moldavie, moldawien,
    moldova, moldova republic of, monaco, monde, mondo, mongolei, mongolia, mongolie, montenegro,
    montserrat, morocco, mosambik, moyen orient, mozambico, mozambique, muang thai, mundo, myanmar,
    nabije oosten, naher osten, namibia, namibie, nauru, near east, nederland, nepal, netherlands,
    netherlands antilles, neukaledonien, neuseeland, nevis, new caledonia, new zealand, nicaragua,
    niederlande, nieuw caledonie, nieuwzeeland, niger, nigeria, nihon, nippon, nippon koku, niue,
    noerdliche marianen, noerdliches amerika, noord afrika, noord amerika, noord europa, noord ierland,
    noord macedonie, noordelijk amerika, noordelijke marianen, noordkorea, noorwegen, nord america,
    nordafrica, nordafrika, nordamerika, nordeuropa, nordic, nordic countries, nordics, nordirland,
    nordkorea, nordliche marianen, nordliches amerika, nordmazedonien, noreg, norfolk, norfolk island,
    norfolkinsel, norge, norteamerica, north africa, north america, north asia, north korea, north
    macedonia, northeast asia, northern africa, northern america, northern asia, northern cyprus,
    northern europe, northern ireland, northern mariana islands, noruega, norvege, norvegia, norway,
    norwegen, nouvelle caledonie, nouvelle zelande, nova caledonia, nova zelandia, ntsc, nueva
    caledonia, nueva zelanda, nueva zelandia, nuova caledonia, nuova zelanda, oceania, oceanie, oeganda,
    oekraine, oesterreich, oezbekistan, olanda, oman, oost afrika, oost azie, oost europa, oost timor,
    oostenrijk, oriente medio, oriente proximo, ostafrika, ostasien, osterreich, osteuropa, osttimor,
    ouganda, ouzbekistan, ozbekiston, ozeanien, paesi bassi, paises baixos, paises baixos caribenhos,
    paises bajos, pakistan, pal, palaos, palastinensische autonomiegebiete, palau, palestijnse gebieden,
    palestine, palestine state of, palestinian territories, panama, papoea nieuw guinea, papouasie
    nouvelle guinee, papua, papua neuguinea, papua new guinea, papua nova guine, papua nueva guinea,
    papua nuova guinea, paquistao, paraguai, paraguay, partie neerlandaise, pays bas, pays bas
    caribeens, pays de galles, peninsula iberica, perou, persia, peru, philippinen, philippines,
    pilipinas, pitcairn, pitcairn islands, pitcairneilanden, pitcairninseln, plurinational, poland,
    polen, polinesia, polinesia francesa, polinesia francese, pologne, polonia, polska, polynesia,
    polynesie, polynesie francaise, polynesien, portogallo, portorico, portugal, principality, principe,
    proche orient, puerto rico, qatar, qazaqstan, quenia, quirguistao, quiribati, r a s chinoise de hong
    kong, r a s chinoise de macao, rae de hong kong, rae de macao, ras di hong kong, ras di macao,
    regiao da micronesia, region micronesienne, regione micronesiana, regno, regno unito, reino, reino
    unido, repubblica, repubblica ceca, repubblica centrafricana, repubblica dominicana, republica,
    republica centroafricana, republica checa, republica democratica del congo, republica do congo,
    republica dominicana, republica tcheca, republiek, republik, republik moldau, republique, republique
    centrafricaine, republique dominicaine, republique tcheque, reuniao, reunion, rhodesia, riunione,
    roemenie, romania, romenia, rossija, rossiya, roumanie, royaume, royaume uni, ruanda, rumaenien,
    rumania, rumanien, rusia, rusland, russia, russian federation, russie, russland, rwanda, rwandese
    republic, saara ocidental, saba, sahara occidental, sahara occidentale, sahel, saint barthelemy,
    saint christophe et nieves, saint helena, saint kitts, saint kitts and nevis, saint kitts e nevis,
    saint kitts und nevis, saint lucia, saint marin, saint martin, saint martin french part, saint
    pierre and miquelon, saint pierre e miquelon, saint pierre en miquelon, saint pierre et miquelon,
    saint pierre und miquelon, saint vincent, saint vincent and grenadines, saint vincent and the
    grenadines, saint vincent e grenadine, saint vincent et les grenadines, saint vincent und die
    grenadinen, sainte helene, sainte lucie, sakartvelo, salomonen, salomonseilanden, salvador, sambia,
    samoa, samoa americana, samoa americane, san bartolome, san cristobal y nieves, san marino, san
    martin, san pedro y miquelon, san vicente y las granadinas, sant elena, santa elena, santa helena,
    santa lucia, santo tome y principe, sao bartolomeu, sao cristovao e nevis, sao martinho, sao pedro e
    miquelao, sao tome, sao tome and principe, sao tome e principe, sao tome et principe, sao tome und
    principe, sao vicente e granadinas, saoedi arabie, saudi, saudi arabia, saudiarabien, scandinavia,
    scandinavie, schotland, schottland, schweden, schweiz, schwiiz,
    scotland,
    scozia, secam, seicheles, senegal,
    serbia, serbia and montenegro, serbie, serbien, serra leoa, servia, servie, severna makedonija,
    seychellen, seychelles, shqiperi, shqiperia, siam, sierra leona, sierra leone, simbabwe, singapore,
    singapour, singapur, singapura, sint eustatius, sint helena, sint maarten, sint maarten dutch part,
    siria, skandinavien, slovacchia, slovak republic, slovakia, slovaquie, slovenia, slovenie,
    slovenija, slovensko, slowakei, slowakije, slowenien, socialist republic, soedan, solomon islands,
    somalia, somalie, somaliland, sonderverwaltungsregion hongkong, sonderverwaltungsregion macau,
    soudan, soudan du sud, south africa, south america, south asia, south korea, south ossetia, south
    sudan, southeast asia, southeastern europe, southern africa, southern asia, southern europe, soviet
    union, spagna, spain, spanien, spanje, spitsbergen en jan mayen, spitzbergen und jan mayen, srbija,
    sri lanka, st barthelemy, st christophe et nieves, st helena, st kitts, st kitts and nevis, st kitts
    e nevis, st kitts und nevis, st lucia, st marin, st martin, st martin french part, st pierre and
    miquelon, st pierre e miquelon, st pierre en miquelon, st pierre et miquelon, st pierre und
    miquelon, st vincent, st vincent and grenadines, st vincent and the grenadines, st vincent e
    grenadine, st vincent et les grenadines, st vincent und die grenadinen, stati uniti, stati uniti d
    america, sub saharaans afrika, sub saharan africa, subsahara afrika, sud est asiatico, sudafrica,
    sudafrika, sudamerica, sudamerika, sudan, sudan del sur, sudao, sudao do sul, sudasien, sudeste
    asiatico, sudeuropa, sudkorea, sudliches afrika, sudostasien, sudsudan, suecia, suedafrika,
    suedamerika, suedasien, suede, suedeuropa, suedkorea, suedliches afrika, suedostasien, suedsudan,
    suica, suid afrika, suisse, suiza, sultanate, suomi, sureste asiatico, surinam, suriname, suriya,
    svalbard, svalbard and jan mayen, svalbard e jan mayen, svalbard et jan mayen, svalbard y jan mayen,
    sverige, svezia, svizra, svizzera, swaziland, sweden, swiss confederation, switzerland, syria,
    syrian arab republic, syrie, syrien, tadjikistan, tadjiquistao, tadschikistan, tadzjikistan,
    tagikistan, tailandia, taiwan, taiwan province of china, tajikistan, tansania, tanzania, tanzania
    united republic of, tanzanie, tayikistan, tchad, tchequia, tchequie, terre australi francesi, terres
    australes francaises, territoires palestiniens, territori palestinesi, territorios australes
    franceses, territorios franceses do sul, territorios palestinos, thailand, thailande, thailandia,
    tibet, timor est, timor leste, timor oriental, tobago, togo, togolese republic, tokelau, tonga,
    transnistria, trinidad, trinidad and tobago, trinidad e tobago, trinidad und tobago, trinidad y
    tobago, trinite et tobago, tristan da cunha, tschad, tschechien, tschechische republik, tsjaad,
    tsjechie, tsjechische republiek, tuerkei, tunesie, tunesien, tunez, tunisia, tunisie, turchia,
    turcomenistao, turkei, turkey, turkije, turkiye, turkiye cumhuriyeti, turkmenistan, turks and
    caicos, turks and caicos islands, turks en caicoseilanden, turks und caicosinseln, turquia, turquie,
    tuvalu, u s outlying islands, uae, ucraina, ucrania, uganda, uk, ukraina, ukraine, ukrayina, ungarn,
    ungheria, uniao europeia, union europea, union europeenne, unione europea, united arab emirates,
    united kingdom, united states, united states minor outlying islands, upper volta, urdun, uruguai,
    uruguay, us minor outlying islands, us virgin islands, usa, usbekistan, ussr, uzbekistan,
    uzbequistao, vanuatu, vaticaanstad, vatican, vatican city, vatikanstadt, venezuela, venezuela
    bolivarian republic of, vereinigte arabische emirate, vereinigte staaten, vereinigte staaten von
    amerika, vereinigtes koenigreich, vereinigtes konigreich, verenigd koninkrijk, verenigde arabische
    emiraten, verenigde staten, verenigde staten van amerika, verre oosten, vicino oriente, viet nam,
    vietna, vietname, virgin islands, virgin islands british, virgin islands u s,
    wales,
    wallis, wallis and
    futuna, wallis e futuna, wallis et futuna, wallis und futuna, wallis y futuna, weihnachtsinsel,
    weissrussland, welt, wereld, west africa, west asia, west germany, west indies, westelijke sahara,
    western africa, western asia, western europe, western sahara, westsahara, wit rusland, world,
    xianggang, yemen, yibuti, yisrael, yugoslavia, zaire, zambia, zambie, zentralafrika,
    zentralafrikanische republik, zentralasien, zhongguo, zhonghua, zhonghua minguo, zimbabue, zimbabwe,
    zuid afrika, zuid amerika, zuid azie, zuid europa, zuid soedan, zuidelijk afrika, zuidkorea,
    zuidoost azie, zweden, zwitserland, zypern
"""

# Words that join geographic names, or lead one.
GEOGRAPHIC_CONNECTORS = """
    and d da de del der des di die do dos du e ed el en et l la las le les los o och oder of og or ou the und van y
"""

# Connectors that do not combine with others, because they spell ordinary words with them, such as "order" or "undo".
LONE_CONNECTORS = "o och oder og or ou"

# Listed places that are more often a video format or an ordinary word, so connectors treat them as such.
NOT_JOINED_AS_PLACES = "pal world"

# Short generic words that "y" does not join, because they spell English words with it, such as "very".
NOT_BEFORE_Y = "and da la the ver"

# Regions and languages that are not places, or are too short for MIN_JOINED_WORD. Connectors join any two of them.
# "world" and "region" are left out because "da y" and "da le" also spell "Day World" and "Dale Region".
JOINED_LANGUAGES = """
    african american arabic asian australian brazilian british canadian cantonese castellano chinese czech da
    danish dansk de deutsch dutch en english es espanol eu eur european fi finnish fr francais french german global
    greek hebrew hindi hungarian indian international it italian italiano j ja japanese jp jpn ko korean latin
    mandarin mexican multi multilang nederlands nihongo nl no norsk norwegian ntscj ntscu pal polish polski
    portugues portuguese pt russian simplified spanish sv svenska swedish taiwanese thai traditional turkish u uk
    us usa worldwide zh
"""

# Words of titles. After "ed" they can also follow an adjective, as in "Polished Crystal".
TITLE_WORDS = """
    alpha black blue crystal diamond emerald fire gold green heart leaf pearl platinum pokemon red ruby sapphire silver
    soul white world yellow
"""

# Generic words that "ed" turns into such an adjective, whole or cut off, as in "Mastered Emerald".
ADJECTIVE_STEMS = "black clean color colour green hack heart leaf pearl polish remaster silver switch yellow"

# Ordinary words that codes and connectors also spell, such as "it e" in "Elite" or "ed en" in "Eden".
ORDINARY_WORDS = """
    bade edda eden elite entry ever fidelity finale fore foreseen frog guinevere mode over rare revered rome thee yule
"""


def _ranges(table: str) -> list[range]:
    bounds = [token.split("-") for token in table.split()]
    return [range(int(b[0], 16), int(b[-1], 16) + 1) for b in bounds]


_ALLOWED = _ranges(ALLOWED_TEXT)
_MARKS = _ranges(COMBINING_MARKS)
_DECORATIVE_MARKS = {int(cp, 16): None for cp in DECORATIVE_MARKS.split()}
_CIRCLED_MARKS = {chr(int(cp, 16)) for cp in CIRCLED_MARKS.split()}
_GENERIC_WORDS = tuple(GENERIC_WORDS.split())
_PLACES = frozenset("".join(name.split()) for name in GEOGRAPHIC_NAMES.split(","))
_WHOLE_WORDS = _PLACES.union(_GENERIC_WORDS)
_GEOGRAPHIC_CONNECTORS = tuple(sorted(GEOGRAPHIC_CONNECTORS.split()))
_LONE_CONNECTORS = frozenset(LONE_CONNECTORS.split())
_NOT_JOINED_AS_PLACES = frozenset(NOT_JOINED_AS_PLACES.split())
_JOINED_PLACES = _PLACES - _NOT_JOINED_AS_PLACES
_ENDS_RUN = _LONE_CONNECTORS.union(("d", "l"))
_NOT_BEFORE_Y = frozenset(NOT_BEFORE_Y.split())
_JOINED_LANGUAGES = frozenset(JOINED_LANGUAGES.split())
_TITLE_WORDS = frozenset(TITLE_WORDS.split())
_ADJECTIVE_STEMS = frozenset(ADJECTIVE_STEMS.split())
_ORDINARY_WORDS = tuple(ORDINARY_WORDS.split())
_CONFUSABLES = {int(cp, 16): group[0] for group in CONFUSABLES.split() for cp in group[2:].split(",")}


def _is_allowed(c: str) -> bool:
    return any(ord(c) in r for r in _ALLOWED)


def _has_visible(text: str) -> bool:
    return any(c != " " and not any(ord(c) in r for r in _MARKS) for c in text)


def _fold(text: str) -> str:
    return unicodedata.normalize("NFKD", text).replace("&", "and")


def _ascii_alphanumerics(text: str) -> str:
    return "".join(c for c in text if c.isascii() and c.isalnum()).lower()


def squash(text: str) -> str:
    return _ascii_alphanumerics(_fold(text))


def skeleton(text: str) -> str:
    """squash() after dropping decorative marks and replacing look-alikes, for names a player only sees.

    Every character is replaced on its own, so the skeleton of a name is that of its parts joined.
    """
    plain = _ascii_alphanumerics(_fold(text.translate(_DECORATIVE_MARKS)).translate(_CONFUSABLES))
    return plain.translate(str.maketrans("01i", "oll")).replace("m", "rn").replace("w", "vv")


def looks_like(builtin: str, name: str) -> bool:
    """True when a player could take name for builtin.

    "Heart & Soul" imitates "Pokemon Heart & Soul" as much as the full name does. Each circled mark may be
    a letter or decoration.
    """
    pokemon = skeleton("pokemon")
    target = skeleton(builtin).removeprefix(pokemon)
    return _can_spell(name, target) or _can_spell(name, pokemon + target)


def _can_spell(name: str, target: str) -> bool:
    """True when some reading of the circled marks in name gives the skeleton target."""
    ends = {0}  # Lengths of target that the characters so far can spell.
    for character in name:
        letters = skeleton(character)
        after = {end + len(letters) for end in ends if target.startswith(letters, end)}
        ends = ends | after if character in _CIRCLED_MARKS else after
        if not ends:
            return False
    return len(target) in ends


def rom_name_stem(name: str) -> str:
    """The name without ROM or archive extensions, which detection ignores."""
    while True:
        stem, dot, extension = name.rpartition(".")
        if not dot or not stem or extension.strip().lower() not in ROM_NAME_EXTENSIONS:
            return name
        name = stem.rstrip()


def is_generic_keyword(plain: str) -> bool:
    """True when a squashed keyword could match a file named only after an official game and its tags.

    Keywords long enough to match inside a run-together name may begin or end partway through a word.
    """
    if any(plain in word for word in _GENERIC_WORDS):
        return True
    partial = len(plain) >= MIN_SUBSTRING_KEYWORD
    reachable = [True] + [False] * len(plain)
    for i in range(len(plain)):
        if i and partial and any(word.endswith(plain[:i]) for word in _GENERIC_WORDS):
            reachable[i] = True
        if not reachable[i]:
            continue
        for word in _GENERIC_WORDS:
            if partial and word.startswith(plain[i:]):
                return True
            if plain.startswith(word, i):
                reachable[i + len(word)] = True
    return reachable[-1]


def is_geographic_keyword(plain: str) -> bool:
    """True when a squashed keyword is only geographic names, generic words and connectors: "pokemonemeraldromania".

    Names count only whole, so "Malice" is not taken for "Mali". Only a generic word of MIN_CUT_WORD letters or
    more may be cut off at either end, as in "eraldRomania".

    Detection ignores separators, so this never sees them: "USAundEU" must be judged exactly as "USA und EU" is.
    Connectors have to join two words or lead one, since a trailing "y" or "e" is usually part of a name.
    """
    size = len(plain)
    partial = size >= MIN_SUBSTRING_KEYWORD
    # The words that can end at each position, and where they begin. An empty one is a cut-off word too short to join.
    words_before: list[set[tuple[str, int]]] = [set() for _ in range(size + 1)]
    for i in range(size):
        if partial and i >= MIN_CUT_WORD and any(word.endswith(plain[:i]) for word in _GENERIC_WORDS):
            words_before[i].update(
                [(word, 0) for word in _GENERIC_WORDS if word.endswith(plain[:i])] if i >= MIN_JOINED_CUT_WORD
                else [("", 0)])
        if i and not words_before[i]:
            continue
        if partial and size - i >= MIN_CUT_WORD and _starts_generic_word(plain[i:]):
            return True
        for end in range(i + 1, size + 1):
            if plain[i:end] in _WHOLE_WORDS:
                words_before[end].add((plain[i:end], i))
        if plain.startswith("and", i):  # "&" is spelled "and". Next to a connector it does not hide the word before it.
            words_before[i + 3].update(words_before[i])
        for connector_end, spelled_out in _connector_runs(plain, i):
            connector = plain[i:connector_end]
            for start in _after_ands(plain, connector_end):
                for end in range(start + 1, size + 1):
                    word = plain[start:end]
                    words = [word] if word in _WHOLE_WORDS else []
                    if not words and partial and end == size and len(word) >= MIN_JOINED_CUT_WORD:
                        words = [whole for whole in _GENERIC_WORDS if whole.startswith(word)]
                    # A lone connector still joins across "&". An elided "l" does not: "Rubyland" has no "l & " in it.
                    direct = start == connector_end or connector in _LONE_CONNECTORS
                    for after in words:
                        if direct and _leads(connector, after) if i == 0 else any(
                                direct and _joins(before, connector, after)
                                or _joins_codes(before, begin, connector, spelled_out, after)
                                and not _in_ordinary_word(plain, before, begin, i, connector_end, after, end)
                                for before, begin in words_before[i]):
                            words_before[end].add((after, start))
    return bool(words_before[size])


def _starts_generic_word(text: str) -> bool:
    return any(word.startswith(text) for word in _GENERIC_WORDS)


def _leads(connector: str, word: str) -> bool:
    """True when one connector can stand before the first word: "LosEstadosUnidos", but not "Elder World"."""
    return connector in _GEOGRAPHIC_CONNECTORS and len(word) >= MIN_JOINED_WORD and (
        len(connector) > 1 or word in _JOINED_PLACES)


def _joins(before: str, connector: str, after: str) -> bool:
    """True when connectors between two words read as joining them, not as letters of an ordinary word.

    Any connector joins a place to a word, or two full words. "ed" is also an English ending, so here it joins only
    places: "Polished Crystal" is a real title. Shorter words need a clear conjunction: "ENundFR" is two languages, but
    "Elite Emerald" is not "it e emerald".
    """
    if connector.startswith("ed"):
        return before in _JOINED_PLACES and after in _JOINED_PLACES
    if before in _JOINED_PLACES or after in _JOINED_PLACES:
        return True
    shortest = min(len(before), len(after))
    return shortest >= MIN_JOINED_WORD or shortest > 1 and connector.startswith(("und", "et"))


def _joins_codes(before: str, begin: int, connector: str, spelled_out: bool, after: str) -> bool:
    """True when connectors that are not letters of an ordinary word join the words around them.

    "Ed." for "edition" joins any two generic words, as in "Emerald JP Ed. Alpha", unless they read as an adjective and
    a title: "Polished Crystal", or "Used Emerald" at the start. "e" and words for "or" join shorter words too, as in
    "Red e Blue", and "y" even joins single letters: "EUR y J". Any connector joins two languages or regions: "DA y FR".
    Several single letters in a row spell too many words, such as "Free" and "Eyes".
    """
    if connector == "ed":
        adjective = before in _ADJECTIVE_STEMS or before == "us" and begin == 0  # "Used Emerald"
        return bool(before) and not (adjective and after in _TITLE_WORDS)
    if before in _JOINED_LANGUAGES and after in _JOINED_LANGUAGES:
        return spelled_out or connector in ("e", "o", "y")
    if connector == "y":
        return len(before) > 1 and before not in _NOT_BEFORE_Y
    return ((connector == "e" or connector in _LONE_CONNECTORS) and min(len(before), len(after)) >= MIN_CODE_WORD
            and not _NOT_JOINED_AS_PLACES.intersection((before, after)))


def _in_ordinary_word(plain: str, before: str, begin: int, start: int, end: int, after: str, after_end: int) -> bool:
    """True when the connector at start..end is part of an ordinary word, not a connector between before and after.

    The word may not begin or stop partway through either of them, as "Enoch" would in "Green och Red". After other
    words, connectors between two languages are read as such: "Emerald FR og DE" has no "Frog" in it, but "Frog EN"
    does.
    """
    codes = before in _JOINED_LANGUAGES and after in _JOINED_LANGUAGES
    return any(plain.startswith(word, at)
               for word in _ORDINARY_WORDS
               for at in (*range(max(0, end - len(word)), begin + 1), start)
               if at <= start and (end == at + len(word) or after_end <= at + len(word))
               and not (codes and at and at in (begin, start)))


def _after_ands(plain: str, start: int) -> list[int]:
    """Where the word after a connector can begin: at start, or after any "&" there, which is spelled "and"."""
    starts = [start]
    while plain.startswith("and", starts[-1]):
        starts.append(starts[-1] + 3)
    return starts


def _connector_runs(plain: str, start: int) -> list[tuple[int, bool]]:
    """The connectors in a row that can begin at start: where each run ends, and whether it has no single letters.

    An elided "d" or "l" belongs to the next word, so it ends the row: "Rubyland" has no "l and" in it. Different
    runs can end at the same place, as "di ed" and "die d" do, so a run is only skipped when its end, whether it is
    spelled out and whether it can continue have all been seen together.
    """
    seen = {(start, True, True)}
    pending = [(start, True, True)]
    for begin, spelled_out, continues in pending:  # Grows while it is walked: first in, first out.
        if not continues:
            continue
        for connector in _GEOGRAPHIC_CONNECTORS:
            if plain.startswith(connector, begin) and (begin == start or connector not in _LONE_CONNECTORS):
                run = (begin + len(connector), spelled_out and len(connector) > 1, connector not in _ENDS_RUN)
                if run not in seen:
                    seen.add(run)
                    pending.append(run)
    return sorted({(end, spelled_out) for end, spelled_out, _ in pending if end > start})


def load_builtins(profiles_dir: Path) -> list[BuiltIn]:
    """The bundled profile catalog. Raises when missing: collisions could not be ruled out."""
    builtins = []
    for path in sorted(profiles_dir.glob("*.json")):
        doc = json.loads(path.read_text(encoding="utf-8"))
        builtins.append(BuiltIn(
            doc["id"], doc["name"], tuple(doc.get("headerTitles") or ()),
            tuple(h.lower() for h in doc.get("sha256Hashes") or ()),
        ))
    if not builtins:
        raise FileNotFoundError(f"No built-in profiles found in {profiles_dir}")
    return builtins


def nesting_depth(text: str) -> int:
    depth = deepest = 0
    in_string = escaped = False
    for c in text:
        if escaped:
            escaped = False
        elif in_string and c == "\\":
            escaped = True
        elif c == '"':
            in_string = not in_string
        elif in_string:
            pass
        elif c in "{[":
            depth += 1
            deepest = max(deepest, depth)
        elif c in "}]":
            depth -= 1
    return deepest


def _unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    out: dict[str, object] = {}
    for key, value in pairs:
        if key in out:
            raise RejectedJson("DUPLICATE_KEY", "An object repeats the same key")
        out[key] = value
    return out


def _bounded_number(convert):
    def parse(literal: str):
        if len(literal) > MAX_NUMBER_CHARS:
            raise RejectedJson("MALFORMED_JSON", "Not valid JSON: number too long")
        return convert(literal)
    return parse


def _reject_constant(name: str):
    raise RejectedJson("MALFORMED_JSON", f"Not valid JSON: {name}")


def parse_json(raw: bytes) -> object:
    if len(raw) > MAX_BYTES:
        raise RejectedJson("OVERSIZED", f"The file is larger than {MAX_BYTES // 1024} KiB")
    if any(b < 0x20 and b not in b"\t\n\r" for b in raw):
        raise RejectedJson("CONTROL_CHARACTER", "The file contains NUL or control bytes")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise RejectedJson("INVALID_ENCODING", "The file is not valid UTF-8 text") from exc
    if nesting_depth(text) > MAX_DEPTH:
        raise RejectedJson("EXCESSIVE_NESTING", f"JSON nesting exceeds {MAX_DEPTH} levels")
    try:
        return json.loads(
            text, object_pairs_hook=_unique_object, parse_constant=_reject_constant,
            parse_int=_bounded_number(int), parse_float=_bounded_number(float),
        )
    except ValueError as exc:
        raise RejectedJson("MALFORMED_JSON", f"Not valid JSON: {exc}") from exc


def _plain_key(key: str) -> str:
    return "".join(c for c in key if c.isascii() and c.isalnum()).lower()


def _is_forbidden(key: str) -> bool:
    plain = _plain_key(key)
    return plain in FORBIDDEN_KEYS or any(part in plain for part in FORBIDDEN_KEY_PARTS)


def _label(key: str) -> str:
    return key if re.fullmatch(r"[A-Za-z0-9_]{1,40}", key) else "<key>"


class Checker:
    def __init__(self, builtins: list[BuiltIn]):
        self.builtins = builtins
        self.errors: list[ManifestError] = []

    def fail(self, field: str, code: str, message: str) -> None:
        error = ManifestError(field, code, message)
        if error not in self.errors:
            self.errors.append(error)

    # ---- Structure ---------------------------------------------------------------------------

    def forbid_escalation(self, node: object, path: str) -> None:
        if isinstance(node, dict):
            for key, value in node.items():
                at = path + _label(key)
                if _is_forbidden(key):
                    self.fail(at, "FORBIDDEN_FIELD",
                              "Community manifests cannot declare memory layouts, verification or code")
                self.forbid_escalation(value, at + ".")
        elif isinstance(node, list):
            for item in node:
                self.forbid_escalation(item, path)

    def known_keys(self, node: dict, path: str, allowed: set[str]) -> None:
        for key in node:
            if key not in allowed and not _is_forbidden(key):
                self.fail(path + _label(key), "UNKNOWN_FIELD", "Unknown field")

    def typed(self, node: dict, path: str, key: str, kind: type, noun: str):
        if key not in node:
            self.fail(path + key, "MISSING_REQUIRED_FIELD", f"{key} is required")
            return None
        if not isinstance(node[key], kind):
            self.fail(path + key, "INVALID_FIELD_TYPE", f"{key} must be {noun}")
            return None
        return node[key]

    def string(self, node: dict, path: str, key: str) -> str | None:
        return self.typed(node, path, key, str, "a string")

    def text(self, node: dict, path: str, key: str, limit: int) -> str | None:
        value = self.string(node, path, key)
        if value is None:
            return None
        if len(value) > limit:
            self.fail(path + key, "STRING_TOO_LONG", f"{key} is limited to {limit} characters")
        elif not all(_is_allowed(c) for c in value):
            self.fail(path + key, "CONTROL_CHARACTER", f"{key} contains control, invisible or unsupported characters")
        elif not value or value[0] == " " or value[-1] == " " or not _has_visible(value):
            self.fail(path + key, "BLANK_OR_PADDED", f"{key} must not be blank or start or end with a space")
        else:
            return value
        return None

    def pattern(self, node: dict, path: str, key: str, regex: re.Pattern, code: str, message: str) -> str | None:
        value = self.string(node, path, key)
        if value is not None and not regex.fullmatch(value):
            self.fail(path + key, code, message)
            return None
        return value

    def url(self, node: dict, path: str, key: str) -> None:
        value = self.string(node, path, key)
        if value is not None and (len(value) > MAX_URL or not HTTPS_URL.fullmatch(value)):
            self.fail(path + key, "INVALID_URL", f"{key} must be a plain https:// web address")

    def choice(self, node: dict, path: str, key: str, options: tuple[str, ...]) -> str | None:
        value = self.string(node, path, key)
        if value is not None and value not in options:
            self.fail(path + key, "INVALID_CHOICE", f"{key} must be one of {', '.join(options)}")
            return None
        return value

    def items(self, node: dict, path: str, key: str, limit: int) -> list:
        if key not in node:
            return []
        value = node[key]
        if not isinstance(value, list):
            self.fail(path + key, "INVALID_FIELD_TYPE", f"{key} must be an array")
        elif not value:
            self.fail(path + key, "EMPTY_LIST", f"{key} must be omitted or non-empty")
        elif len(value) > limit:
            self.fail(path + key, "TOO_MANY_ITEMS", f"{key} is limited to {limit} entries")
        else:
            return value
        return []

    def strings(self, node: dict, path: str, key: str, limit: int, check) -> bool:
        """Checks each entry; True when the list holds any."""
        seen: set[str] = set()
        values = self.items(node, path, key, limit)
        for i, item in enumerate(values):
            at = f"{path}{key}[{i}]"
            if not isinstance(item, str):
                self.fail(at, "INVALID_FIELD_TYPE", f"{key} entries must be strings")
            elif item in seen:
                self.fail(at, "DUPLICATE_ITEM", f"{key} repeats an entry")
            else:
                seen.add(item)
                check(at, item)
        return bool(values)

    # ---- Manifest ----------------------------------------------------------------------------

    def manifest(self, root: dict) -> None:
        self.forbid_escalation(root, "")
        self.known_keys(root, "", ROOT_KEYS)

        version = root.get("schemaVersion")
        if version is None:
            self.fail("schemaVersion", "MISSING_REQUIRED_FIELD", "schemaVersion is required")
        elif not isinstance(version, int) or isinstance(version, bool):
            self.fail("schemaVersion", "INVALID_FIELD_TYPE", "schemaVersion must be an integer")
        elif version != SCHEMA_VERSION:
            self.fail("schemaVersion", "UNSUPPORTED_SCHEMA_VERSION", "Only schemaVersion 1 is supported")

        self.manifest_id(root)
        name = self.text(root, "", "displayName", 64)
        if name is not None and (not squash(name) or any(looks_like(b.name, name) for b in self.builtins)):
            self.fail("displayName", "BUILTIN_NAME_COLLISION",
                      "displayName must not match or imitate a built-in profile name")
        self.text(root, "", "author", 64)
        self.pattern(root, "", "version", VERSION, "INVALID_VERSION",
                     "version may use letters, digits and . _ + - (max 32)")
        self.text(root, "", "description", 500)
        if "sourceUrl" in root:
            self.url(root, "", "sourceUrl")
        console = self.choice(root, "", "console", CONSOLES)

        detection = self.typed(root, "", "detection", dict, "an object")
        capabilities = self.typed(root, "", "capabilities", dict, "an object")
        if detection is not None:
            self.detection(detection, console)
        if capabilities is not None:
            self.capabilities(capabilities)

    def manifest_id(self, root: dict) -> None:
        value = self.pattern(
            root, "", "manifestId", MANIFEST_ID, "INVALID_MANIFEST_ID",
            "manifestId must be 2-48 characters of a-z, 0-9, _ or -, starting with a letter or digit")
        if value is None:
            return
        normalized = value.replace("-", "_")
        if (normalized.startswith("vanilla") or normalized == UNSUPPORTED_PROFILE_ID
                or any(b.id == normalized for b in self.builtins)):
            self.fail("manifestId", "BUILTIN_ID_COLLISION", "manifestId is reserved for a built-in profile")

    def detection(self, node: dict, console: str | None) -> None:
        path = "detection."
        self.known_keys(node, path, DETECTION_KEYS)
        before = len(self.errors)
        has_sha = self.strings(node, path, "sha256", MAX_SHA256, self.sha256)
        rom_code = None
        if "romCode" in node:
            rom_code = self.pattern(node, path, "romCode", ROM_CODE, "INVALID_ROM_CODE",
                                    "romCode must be 4 characters of A-Z or 0-9")
            if rom_code is not None and console not in (None, "gba"):
                self.fail("detection.romCode", "ROM_CODE_UNSUPPORTED_CONSOLE",
                          "romCode is only defined for gba manifests")
        has_keywords = self.strings(node, path, "headerKeywords", MAX_KEYWORDS, self.keyword)
        if len(self.errors) == before and not has_sha and not has_keywords:
            if rom_code is None:
                self.fail("detection", "NO_DETECTION_RULE",
                          "detection needs a sha256, a headerKeyword or a distinct romCode")
            elif rom_code[:3] in VANILLA_ROM_CODE_PREFIXES:
                self.fail("detection.romCode", "VANILLA_HEADER_HIJACK",
                          "A retail game code needs an exact sha256 or a distinct headerKeyword")

    def sha256(self, field: str, value: str) -> None:
        if not SHA256.fullmatch(value):
            self.fail(field, "INVALID_SHA256", "sha256 must be 64 lowercase hex characters")
        elif any(value in b.sha256 for b in self.builtins):
            self.fail(field, "BUILTIN_SHA256_COLLISION", "This ROM hash belongs to a built-in profile")

    def keyword(self, field: str, value: str) -> None:
        stem = rom_name_stem(value)  # Detection ignores extensions, so "USA.gba" is judged as "USA".
        plain = squash(stem)
        if not KEYWORD.fullmatch(value) or len(squash(value)) < 4:
            self.fail(field, "INVALID_KEYWORD", "headerKeywords need 4-32 plain characters")
        elif GAME_CODE_LIKE.fullmatch(stem.strip().upper()):
            self.fail(field, "VANILLA_HEADER_HIJACK", "A game code is not a distinct hack keyword")
        elif is_generic_keyword(plain) or is_geographic_keyword(plain):
            self.fail(field, "GENERIC_KEYWORD", "This keyword would match official games")
        elif len(plain) < 4:
            self.fail(field, "INVALID_KEYWORD", "headerKeywords need 4-32 plain characters")
        elif any(plain == squash(b.name) or any(plain == squash(k) for k in b.keywords) for b in self.builtins):
            self.fail(field, "BUILTIN_KEYWORD_COLLISION", "This keyword belongs to a built-in profile")

    def capabilities(self, node: dict) -> None:
        path = "capabilities."
        self.known_keys(node, path, CAPABILITY_KEYS)
        self.choice(node, path, "calcFamily", CALC_FAMILIES)
        if "evPolicy" in node:
            self.choice(node, path, "evPolicy", EV_POLICIES)
        self.level_caps(node)
        if "notes" in node:
            self.text(node, path, "notes", 2000)
        for i, item in enumerate(self.items(node, path, "guideLinks", MAX_GUIDE_LINKS)):
            at = f"{path}guideLinks[{i}]"
            if not isinstance(item, dict):
                self.fail(at, "INVALID_FIELD_TYPE", "Each guide link must be an object")
                continue
            self.known_keys(item, at + ".", GUIDE_LINK_KEYS)
            self.text(item, at + ".", "label", 64)
            self.url(item, at + ".", "url")

    def level_caps(self, node: dict) -> None:
        milestones: set[str] = set()
        previous = 0
        for i, item in enumerate(self.items(node, "capabilities.", "levelCaps", MAX_LEVEL_CAPS)):
            at = f"capabilities.levelCaps[{i}]"
            if not isinstance(item, dict):
                self.fail(at, "INVALID_FIELD_TYPE", "Each level cap must be an object")
                continue
            self.known_keys(item, at + ".", LEVEL_CAP_KEYS)
            milestone = self.text(item, at + ".", "milestone", 64)
            if milestone is not None:
                if milestone in milestones:
                    self.fail(at + ".milestone", "DUPLICATE_ITEM", "Level caps repeat a milestone")
                milestones.add(milestone)
            if "level" not in item:
                self.fail(at + ".level", "MISSING_REQUIRED_FIELD", "level is required")
                continue
            level = item["level"]
            if not isinstance(level, int) or isinstance(level, bool) or not 1 <= level <= 100:
                self.fail(at + ".level", "INVALID_LEVEL", "level must be an integer from 1 to 100")
                continue
            if level <= previous:
                self.fail(at + ".level", "LEVEL_CAPS_NOT_ASCENDING", "Level caps must strictly increase")
            previous = level


def validate(raw: bytes, builtins: list[BuiltIn]) -> tuple[object, list[ManifestError]]:
    """Returns the parsed document and its errors; no errors means the app would accept it."""
    try:
        root = parse_json(raw)
    except RejectedJson as exc:
        return None, [ManifestError("<file>", exc.code, str(exc))]
    if not isinstance(root, dict):
        return root, [ManifestError("<file>", "INVALID_ROOT_TYPE", "The manifest must be a JSON object")]
    if not builtins:
        return root, [ManifestError("<file>", "BUILTIN_CATALOG_UNAVAILABLE",
                                    "Built-in profiles are unavailable, so collisions cannot be checked")]
    checker = Checker(builtins)
    checker.manifest(root)
    return root, checker.errors


def canonical_digest(document: object) -> str:
    """The digest DualDex records and shows for an accepted manifest."""
    text = json.dumps(document, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate DualDex community manifests (schema v1).")
    parser.add_argument("manifests", nargs="+", type=Path)
    parser.add_argument("--profiles-dir", type=Path, default=DEFAULT_PROFILES_DIR,
                        help="built-in profile directory used for collision checks")
    args = parser.parse_args(argv)
    try:
        builtins = load_builtins(args.profiles_dir)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        print(f"error: cannot load built-in profiles: {exc}", file=sys.stderr)
        return 2

    failed = False
    for path in args.manifests:
        try:
            with path.open("rb") as stream:
                raw = stream.read(MAX_BYTES + 1)
        except OSError as exc:
            print(f"FAIL {path}: {exc.strerror}")
            failed = True
            continue
        document, errors = validate(raw, builtins)
        if errors:
            failed = True
            print(f"FAIL {path}")
            for error in errors:
                print(f"  [{error.code}] {error.field}: {error.message}")
        else:
            print(f"OK   {path} (sha256 {canonical_digest(document)})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
