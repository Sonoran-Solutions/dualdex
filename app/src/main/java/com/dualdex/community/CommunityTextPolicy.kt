package com.dualdex.community

import com.dualdex.romhack.RomHackDetector
import java.text.Normalizer

/**
 * Which characters manifest text may contain, and when two names look the same.
 *
 * The tables are written out instead of asking [Character.getType] because the Unicode version
 * differs between Android releases, the JDK and Python. `validate_community_manifest.py` holds
 * identical copies of them all, and its tests compare them.
 */
internal object CommunityTextPolicy {

    /**
     * Accepted code point ranges: Latin, Greek, Cyrillic, Hebrew, Arabic, Devanagari, Thai, kana,
     * Hangul, CJK, common punctuation and emoji. Controls, formatting, fillers, joiners, variation
     * selectors, private use and everything unlisted are refused.
     */
    internal const val ALLOWED_TEXT = """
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

    /** The accepted marks that draw nothing without a base character. */
    internal const val COMBINING_MARKS = """
        0300-0331 05B0-05BD 05BF 05C1-05C2 064B-0652 0670 0900-0903 093A-093C 093E-094F 0951-0957 0962-0963
        0E31 0E34-0E3A 0E47-0E4E 3099-309A
    """

    /** `letter:code points` that are easily read as that ASCII letter, after compatibility folding. */
    internal const val CONFUSABLES = """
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

    /** Trademark, service, registered and copyright marks, which NFKD may spell out (`™` as `TM`). */
    internal const val DECORATIVE_MARKS = "2122 2120 00AE 00A9"

    /** Circled R and C, which can pass for `®` and `©` or for the letters themselves. */
    internal const val CIRCLED_MARKS = "24C7 24E1 24B8 24D2"

    /** Words of official titles, regions, languages, revisions, dump tags, formats and retail game codes. */
    internal const val GENERIC_WORDS = """
        pokemon version edition game boy advance color colour nintendo ds dsi switch online wii and red blue
        green yellow gold silver crystal ruby sapphire emerald fire leaf diamond pearl platinum heart soul
        black white usa us eur eu europe european jpn jp japan japanese nihongo world america american latin
        canada canadian mexico brazil brasil brazilian portugal portuguese portugues france french francais
        germany german deutsch deutschland austria switzerland spain spanish espana espanol castellano italy
        italian italia italiano uk england english british ireland netherlands dutch nederlands belgium
        sweden swedish svenska norway norwegian norsk denmark danish dansk finland finnish suomi scandinavia
        poland polish polski russia russian czech hungary hungarian greece greek turkey turkish israel
        hebrew arabic india indonesia thailand vietnam asia china chinese simplified traditional taiwan
        taiwanese hong kong hongkong korea korean australia australian new zealand north south east west
        central united states kingdom great britain mexican asian international global worldwide multilang
        region standard classic deluxe complete update updated remake remaster en fr de es it ja ko zh pt nl
        sv no da fi u j multi language languages translation translated retail official original rev reva
        revb revc revd revision ver v0 v1 v2 v3 v4 v5 v6 v7 v8 v9 0 1 2 3 4 5 6 7 8 9 alpha beta final demo
        proto prototype sample promo debug kiosk unl unlicensed bootleg pirate aftermarket homebrew virtual
        console rom roms romhack hack mod modded patch patched fix fixed clean trimmed untrimmed verified
        unverified dump good bad overdump intro nointro redump tosec goodtools goodgba goodgbx goodgbc
        goodgb goodnds gba agb gb sgb gbc cgb dmg gbx nds ndsi ntr bin zip rar 7z bpee bpej bped bpef bpei
        bpes bpre bprj bprd bprf bpri bprs bpge bpgj bpgd bpgf bpgi bpgs axve axvj axvd axvf axvi axvs axpe
        axpj axpd axpf axpi axps
        of the for in la el republic federation commonwealth democratic peoples people state union island
        islands africa african oceania americas indian scotland wales singapore malaysia philippines ukraine
        argentina chile colombia peru mandarin cantonese hindi thai pal ntsc ntscu ntscj
    """

    /**
     * Comma-separated countries, territories and world regions: every ISO 3166-1 entry, with the names used in
     * English, Spanish, French, German, Italian, Portuguese and Dutch, and common names in local languages.
     */
    internal const val GEOGRAPHIC_NAMES = """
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

    /** Words that join geographic names, or lead one. */
    internal const val GEOGRAPHIC_CONNECTORS = """
        and d da de del der des di die do dos du e ed el en et l la las le les los o och oder of og or ou the und van y
    """

    /** Connectors that do not combine with others, because they spell ordinary words with them, such as "order". */
    internal const val LONE_CONNECTORS = "o och oder og or ou"

    /** Listed places that are more often a video format or an ordinary word, so connectors treat them as such. */
    internal const val NOT_JOINED_AS_PLACES = "pal world"

    /** Short generic words that "y" does not join, because they spell English words with it, such as "very". */
    internal const val NOT_BEFORE_Y = "and da la the ver"

    /**
     * Regions and languages that are not places, or are too short for [MIN_JOINED_WORD]. Connectors join any
     * two of them. "world" and "region" are left out because "da y" and "da le" also spell "Day World" and
     * "Dale Region".
     */
    internal const val JOINED_LANGUAGES = """
        african american arabic asian australian brazilian british canadian cantonese castellano chinese czech da danish
        dansk de deutsch dutch en english es espanol eu eur european fi finnish fr francais french german global greek
        hebrew hindi hungarian indian international it italian italiano j ja japanese jp jpn ko korean latin mandarin
        mexican multi multilang nederlands nihongo nl no norsk norwegian ntscj ntscu pal polish polski portugues
        portuguese pt russian simplified spanish sv svenska swedish taiwanese thai traditional turkish u uk us usa
        worldwide zh
    """

    /** Words of titles. After "ed" they can also follow an adjective, as in "Polished Crystal". */
    internal const val TITLE_WORDS = """
        alpha black blue crystal diamond emerald fire gold green heart leaf pearl platinum pokemon red ruby sapphire silver
        soul white world yellow
    """

    /** Generic words that "ed" turns into such an adjective, whole or cut off, as in "Mastered Emerald". */
    internal const val ADJECTIVE_STEMS = """
        black clean color colour green hack heart leaf pearl polish remaster silver switch yellow
    """

    /** Ordinary words that codes and connectors also spell, such as "it e" in "Elite" or "ed en" in "Eden". */
    internal const val ORDINARY_WORDS = """
        bade edda eden elite entry ever fidelity finale fore foreseen frog guinevere mode over rare revered rome thee yule
    """

    /** The shortest cut-off word recognized next to a geographic name. */
    private const val MIN_CUT_WORD = 4

    /** The shortest one recognized next to a connector: "Descent" is not "des" and a cut-off "central". */
    private const val MIN_JOINED_CUT_WORD = 5

    /** The shortest word that connectors join to any other. Shorter codes also occur inside ordinary words. */
    private const val MIN_JOINED_WORD = 4

    /** The shortest word that "e" and words for "or" join to any other. */
    private const val MIN_CODE_WORD = 3

    private val allowed = ranges(ALLOWED_TEXT)
    private val marks = ranges(COMBINING_MARKS)
    private val decorativeMarks = characters(DECORATIVE_MARKS)
    private val circledMarks = characters(CIRCLED_MARKS)
    private val genericWords = tokens(GENERIC_WORDS)
    private val places = GEOGRAPHIC_NAMES.split(',').map { tokens(it).joinToString("") }.toSet()
    private val wholeWords = (genericWords + places).toSet()
    private val geographicConnectors = tokens(GEOGRAPHIC_CONNECTORS).sorted()
    private val loneConnectors = tokens(LONE_CONNECTORS).toSet()
    private val endsRun = loneConnectors + setOf("d", "l")
    private val notJoinedAsPlaces = tokens(NOT_JOINED_AS_PLACES).toSet()
    private val joinedPlaces = places - notJoinedAsPlaces
    private val notBeforeY = tokens(NOT_BEFORE_Y).toSet()
    private val joinedLanguages = tokens(JOINED_LANGUAGES).toSet()
    private val titleWords = tokens(TITLE_WORDS).toSet()
    private val adjectiveStems = tokens(ADJECTIVE_STEMS).toSet()
    private val ordinaryWords = tokens(ORDINARY_WORDS)
    private val confusables: Map<Char, Char> = tokens(CONFUSABLES).flatMap { group ->
        group.substring(2).split(',').map { it.toInt(16).toChar() to group[0] }
    }.toMap()

    private fun tokens(table: String): List<String> = table.trim().split(Regex("\\s+"))

    private fun characters(table: String): Set<Char> = tokens(table).map { it.toInt(16).toChar() }.toSet()

    private fun ranges(table: String): List<IntRange> = tokens(table).map { token ->
        token.substringBefore('-').toInt(16)..token.substringAfter('-').toInt(16)
    }

    fun isAllowed(codePoint: Int): Boolean = allowed.any { codePoint in it }

    /** True when [text], already limited to allowed characters, shows more than spaces and marks. */
    fun hasVisibleCharacter(text: String): Boolean =
        text.codePoints().anyMatch { cp -> cp != ' '.code && marks.none { cp in it } }

    /** Accent-folded lowercase ASCII alphanumerics, so "Pokémon Emerald" cannot pass as a new name. */
    fun squash(text: String): String = asciiAlphanumerics(fold(text))

    /**
     * [squash] after dropping decorative marks and replacing look-alikes, for names a player only sees.
     * Every character is replaced on its own, so the skeleton of a name is that of its parts joined.
     */
    fun skeleton(text: String): String {
        val replaced = fold(text.filterNot { it in decorativeMarks }).map { confusables[it] ?: it }.joinToString("")
        return asciiAlphanumerics(replaced)
            .replace('0', 'o').replace('1', 'l').replace('i', 'l')
            .replace("m", "rn").replace("w", "vv")
    }

    /**
     * True when a player could take [name] for [builtIn]. "Heart & Soul" imitates "Pokemon Heart & Soul"
     * as much as the full name does. Each circled mark may be a letter or decoration.
     */
    fun looksLike(builtIn: String, name: String): Boolean {
        val pokemon = skeleton("pokemon")
        val target = skeleton(builtIn).removePrefix(pokemon)
        return canSpell(name, target) || canSpell(name, pokemon + target)
    }

    /** True when some reading of the circled marks in [name] gives the skeleton [target]. */
    private fun canSpell(name: String, target: String): Boolean {
        var ends = setOf(0) // Lengths of target that the characters so far can spell.
        for (codePoint in name.codePoints().toArray()) {
            val character = String(Character.toChars(codePoint))
            val letters = skeleton(character)
            val next = ends.filter { target.startsWith(letters, it) }.map { it + letters.length }.toSet()
            ends = if (character[0] in circledMarks) ends + next else next
            if (ends.isEmpty()) return false
        }
        return target.length in ends
    }

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace("&", "and")

    private fun asciiAlphanumerics(text: String): String =
        text.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.lowercase()

    /**
     * True when a [squash]ed keyword could match a file that is only named after an official game and
     * the usual tags, such as `Pokemon Emerald (USA, Europe) (Rev 1)`. Keywords long enough to match
     * inside a run-together name may also begin or end partway through a word.
     */
    fun isGenericKeyword(plain: String): Boolean {
        if (genericWords.any { plain in it }) return true
        val partial = plain.length >= RomHackDetector.MIN_SUBSTRING_KEYWORD
        val reachable = BooleanArray(plain.length + 1)
        reachable[0] = true
        for (i in plain.indices) {
            if (i > 0 && partial && genericWords.any { it.endsWith(plain.substring(0, i)) }) reachable[i] = true
            if (!reachable[i]) continue
            val rest = plain.substring(i)
            for (word in genericWords) {
                if (partial && word.startsWith(rest)) return true
                if (rest.startsWith(word)) reachable[i + word.length] = true
            }
        }
        return reachable[plain.length]
    }

    /**
     * True when a [squash]ed keyword is only geographic names, generic words and connectors, such as
     * "pokemonemeraldromania". Names count only whole, so "Malice" is not taken for "Mali". Only a generic word
     * of [MIN_CUT_WORD] letters or more may be cut off at either end, as in "eraldRomania".
     *
     * Detection ignores separators, so this never sees them: "USAundEU" must be judged exactly as "USA und EU"
     * is. Connectors have to join two words or lead one, since a trailing "y" or "e" is usually part of a name.
     */
    fun isGeographicKeyword(plain: String): Boolean {
        val size = plain.length
        val partial = size >= RomHackDetector.MIN_SUBSTRING_KEYWORD
        // The words that can end at each position, and where they begin. An empty one is a cut-off word too short to join.
        val wordsBefore = Array(size + 1) { HashSet<Pair<String, Int>>() }
        for (i in 0 until size) {
            if (partial && i >= MIN_CUT_WORD) {
                val cutWords = genericWords.filter { it.endsWith(plain.substring(0, i)) }
                if (cutWords.isNotEmpty()) {
                    wordsBefore[i].addAll((if (i >= MIN_JOINED_CUT_WORD) cutWords else listOf("")).map { it to 0 })
                }
            }
            if (i > 0 && wordsBefore[i].isEmpty()) continue
            if (partial && size - i >= MIN_CUT_WORD && startsGenericWord(plain.substring(i))) return true
            for (end in i + 1..size) {
                val word = plain.substring(i, end)
                if (word in wholeWords) wordsBefore[end].add(word to i)
            }
            // "&" is spelled "and". Next to a connector it does not hide the word before it.
            if (plain.startsWith("and", i)) wordsBefore[i + 3].addAll(wordsBefore[i])
            for ((connectorEnd, spelledOut) in connectorRuns(plain, i)) {
                val connector = plain.substring(i, connectorEnd)
                for (start in afterAnds(plain, connectorEnd)) for (end in start + 1..size) {
                    val word = plain.substring(start, end)
                    val words = when {
                        word in wholeWords -> listOf(word)
                        partial && end == size && word.length >= MIN_JOINED_CUT_WORD -> genericWords.filter { it.startsWith(word) }
                        else -> continue
                    }
                    wordsBefore[end].addAll(words.filter { after ->
                        // A lone connector still joins across "&". An elided "l" does not: "Rubyland" has no "l & " in it.
                        val direct = start == connectorEnd || connector in loneConnectors
                        if (i == 0) direct && leads(connector, after) else wordsBefore[i].any { (before, begin) ->
                            direct && joins(before, connector, after) ||
                                joinsCodes(before, begin, connector, spelledOut, after) &&
                                !inOrdinaryWord(plain, before, begin, i, connectorEnd, after, end)
                        }
                    }.map { it to start })
                }
            }
        }
        return wordsBefore[size].isNotEmpty()
    }

    private fun startsGenericWord(text: String): Boolean = genericWords.any { it.startsWith(text) }

    /** True when one connector can stand before the first word: "LosEstadosUnidos", but not "Elder World". */
    private fun leads(connector: String, word: String): Boolean =
        connector in geographicConnectors && word.length >= MIN_JOINED_WORD &&
            (connector.length > 1 || word in joinedPlaces)

    /**
     * True when connectors between two words read as joining them, not as letters of an ordinary word.
     *
     * Any connector joins a place to a word, or two full words. "ed" is also an English ending, so here it
     * joins only places: "Polished Crystal" is a real title. Shorter words need a clear conjunction: "ENundFR" is
     * two languages, but "Elite Emerald" is not "it e emerald".
     */
    private fun joins(before: String, connector: String, after: String): Boolean {
        if (connector.startsWith("ed")) return before in joinedPlaces && after in joinedPlaces
        if (before in joinedPlaces || after in joinedPlaces) return true
        val shortest = minOf(before.length, after.length)
        return shortest >= MIN_JOINED_WORD ||
            shortest > 1 && (connector.startsWith("und") || connector.startsWith("et"))
    }

    /**
     * True when connectors that are not letters of an ordinary word join the words around them.
     *
     * "Ed." for "edition" joins any two generic words, as in "Emerald JP Ed. Alpha", unless they read as an adjective
     * and a title: "Polished Crystal", or "Used Emerald" at the start. "e" and words for "or" join shorter words
     * too, as in "Red e Blue", and "y" even joins single letters: "EUR y J". Any connector joins two languages or
     * regions: "DA y FR". Several single letters in a row spell too many words, such as "Free" and "Eyes".
     */
    private fun joinsCodes(
        before: String, begin: Int, connector: String, spelledOut: Boolean, after: String
    ): Boolean = when {
        connector == "ed" -> {
            val adjective = before in adjectiveStems || before == "us" && begin == 0 // "Used Emerald"
            before.isNotEmpty() && !(adjective && after in titleWords)
        }
        before in joinedLanguages && after in joinedLanguages -> spelledOut || connector in setOf("e", "o", "y")
        connector == "y" -> before.length > 1 && before !in notBeforeY
        else -> (connector == "e" || connector in loneConnectors) &&
            minOf(before.length, after.length) >= MIN_CODE_WORD &&
            before !in notJoinedAsPlaces && after !in notJoinedAsPlaces
    }

    /**
     * True when the connector at [start]..[end] is part of an ordinary word, not a connector between [before] and
     * [after]. The word may not begin or stop partway through either of them, as "Enoch" would in "Green och Red".
     * After other words, connectors between two languages are read as such: "Emerald FR og DE" has no "Frog" in it,
     * but "Frog EN" does.
     */
    private fun inOrdinaryWord(
        plain: String, before: String, begin: Int, start: Int, end: Int, after: String, afterEnd: Int
    ): Boolean {
        val codes = before in joinedLanguages && after in joinedLanguages
        return ordinaryWords.any { word ->
            ((maxOf(0, end - word.length)..begin) + start).any { at ->
                at <= start && plain.startsWith(word, at) &&
                    (end == at + word.length || afterEnd <= at + word.length) &&
                    !(codes && at > 0 && (at == begin || at == start))
            }
        }
    }

    /** Where the word after a connector can begin: at [start], or after any "&" there, which is spelled "and". */
    private fun afterAnds(plain: String, start: Int): List<Int> =
        generateSequence(start) { it + 3 }.takeWhile { it == start || plain.startsWith("and", it - 3) }.toList()

    /** Connectors in a row up to [end]. [spelledOut] means none is a single letter, [continues] that more can follow. */
    private data class ConnectorRun(val end: Int, val spelledOut: Boolean, val continues: Boolean)

    /**
     * The connectors in a row that can begin at [start]: where each run ends, and whether it is spelled out.
     *
     * An elided "d" or "l" belongs to the next word, so it ends the row: "Rubyland" has no "l and" in it. Different
     * runs can end at the same place, as "di ed" and "die d" do, so a run is only skipped when its end, whether it
     * is spelled out and whether it can continue have all been seen together.
     */
    private fun connectorRuns(plain: String, start: Int): List<Pair<Int, Boolean>> {
        val runs = linkedSetOf<ConnectorRun>()
        val pending = ArrayDeque(listOf(ConnectorRun(start, spelledOut = true, continues = true)))
        while (pending.isNotEmpty()) {
            val run = pending.removeFirst()
            if (!run.continues) continue
            for (connector in geographicConnectors) {
                if (!plain.startsWith(connector, run.end)) continue
                if (run.end > start && connector in loneConnectors) continue
                val next = ConnectorRun(
                    run.end + connector.length, run.spelledOut && connector.length > 1, connector !in endsRun)
                if (runs.add(next)) pending.add(next)
            }
        }
        return runs.map { it.end to it.spelledOut }.distinct().sortedWith(compareBy({ it.first }, { it.second }))
    }
}
