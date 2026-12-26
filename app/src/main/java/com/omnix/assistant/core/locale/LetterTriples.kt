package com.omnix.assistant.core.locale

/**
 * Насколько ([share]) текст похож на русский или туркменский: доля троек букв из полутора тысяч самых
 * частых в языке. Тройки посчитаны по фразам дикторов, командам и текстам приложения (26.12).
 */
internal object LetterTriples {

    val RUSSIAN: Set<String> by lazy { triples(RU) }
    val TURKMEN: Set<String> by lazy { triples(TK) }

    /** От 0 до 1; текст без букв — 0. */
    fun share(text: String, language: Set<String>): Double {
        val found = of(text)
        return if (found.isEmpty()) 0.0 else found.count { it in language }.toDouble() / found.size
    }

    /** Доля неповторяющихся троек: у речи близко к 1, у «m m m m» и «eeeee» — к 0. */
    fun variety(text: String): Double {
        val found = of(text)
        return if (found.isEmpty()) 0.0 else found.distinct().size.toDouble() / found.size
    }

    private fun of(text: String): List<String> =
        WORD.findAll(text.lowercase().replace('ё', 'е')).flatMap { " ${it.value} ".windowedSequence(SIZE) }.toList()

    private fun triples(packed: String): Set<String> = packed.chunked(SIZE).toHashSet()

    private const val SIZE = 3
    private val WORD = Regex("\\p{L}+")

    private const val RU =
        " а  ад ак ан ар ба бе бл бо бр бу бы в  ва вв вд ве вз ви вк вн во вп вр вс вы га гд ге гл го гр да" +
        " дв де дж ди дл дн до др ду ег ее ей ем ес ещ жд же жи за зв зд зн и  иг из ии ил им ин ис их к  ка" +
        " ки кл кн ко кр кт ку ле ли ло лу лю ма ме ми мн мо му мы на не ни но ну о  об ог од ок ом он оп ос" +
        " от оф оч па пе пи пл по пр пу пя ра ре ро ру с  са св сд се си ск сл см сн со сп ср ст су сц та тв" +
        " те ти то тр ту ты у  уб ув уд уж ул ум уп ус ут фа фо ха хо хр це ча че чи чт чу ша ше эк эт я  яз" +
        " ярабоабуабыав аваавеавиавлавнавтавьагаагоаград адаадеадиадоаемаетаешажааждажеажиажмаз азаазбазвазг" +
        "аздазиазоазразуазыай айдайлайнайтак акаакиакоакрактал алаалеалиалоалсалуальам амаамеамиамоамуамяан " +
        "анаанданеанианнаноантаняапиапоапрапуараареариарлароаррартаруарьаряас асиаскаснаспассастасьат атаате" +
        "атиатнатоатыатьаушах ациачаачеачиашеашиашнаю аютая ба бавбакбатбе безбелбербесби билбирбитблаблеблю" +
        "бнобо бойболборботбрабробудбуйбщебы былбысбытбычбя ва ваевайвалвамванварвасватвашваюваяввеве ведвек" +
        "велвенвервесветвечвзгвидвижвилвинвитвклвлевлявнивново вовводвоевозвоивойволвонворвосвотвравревсевст" +
        "втовтрвуквшивы выбвыевыйвыквымвыпвырвысвыхвь вязга галгаргдагдегерги глагляго говгодголгомгоргосгот" +
        "грагрогругу да давдаждалдандардатдвадвиде девдейделдендердесдетджеди дилдиндитдклдледлидляднаднедни" +
        "дноднядо добдовдокдолдомдордосдрадредрудстду думдуюды дь ебеебяев еваевеевоегдегоед едеедиедледнедо" +
        "едуее ежаеждежиежнез езаезней ейсейчек екаеклекоекрексектекуел елаелеелиелоелыельем емеемнемуемяен " +
        "енаенеениенненоентеныеньеняепеепоер ераервергердереержериеркермернероерперсертеруерхерьеряес есееск" +
        "еслеснеспестесьесяет етаетеетиетоетсеттетыетьефоех ец ечаечеечиечнешаешеешиешьещеею жалждаждеждужды" +
        "же желженжетжи живжизжилжимжитжмижножныжу за забзавзагзадзакзалзамзанзапзарзасзатзвазвезвозвузглзго" +
        "здаздездозмезмозназовзрезу зывзыкибуив иваивиивнивоивыигридаидеидиие иемижеиз измизнии ий ик икаики" +
        "икникоикрил илаилиилоилсильим имаимеимиимоин инаинеиниинниноинтинуиняионираироисаискисписсистисьит " +
        "итаитеитситьих ихоицеичеичнишиишкишьию ия йдейдийкайкийл йстйтейтийчака кажказкаккалкамкаркахкачкая" +
        "ке ки киекийклоклыклюкнокнуко ковкогкоекоикойколкомконкопкоркоскоткракрекрикрокрыкстктиктоку кудкур" +
        "ла лавладлазлайлаклалланласлатле ледлеелейлекленлетлефлжалжили ливликлинлислитлицличлишло ловлоглод" +
        "ложлокломлослсялу лучлушлчалы лыйлыклышль льзлькльнльсльшлю люблюдлючля лядляема магмаемалмамманмар" +
        "матмашмаюме медмеемежмелменмермесметмешми микмилминмиомирмисмитмкомлемнамнемнимномо могмодмоеможмой" +
        "молмотмпьму музмчемы мысмя мятна набнавнаднаенажназнайнакналнамнаннапнарнаснатнауначнашнаюнаяне нев" +
        "негнеднеенейнелнемненнепнернеснетнечни нибниениинийникнилнимнитнихницничниюниянниннонныно новногное" +
        "нойномносночнт нтентону нужнулнутнуюнцины ныеныйнымныхнь нькню ня нялнятобаобеобиоблобнобообробуобщ" +
        "обыов оваовеовиовковловновоовтовыог огаогдогиоглогоогрогуод одаодеодиодкоднодоодуодыое оегоеможаоже" +
        "ожиожнозвоздозмозноитой ойкойнойсойток окаокиокоолеолжолиолнолоолуолчольоляом омаомеомиомкомномоомп" +
        "омуомчон онаонеонионоончоняообопаопиопропуор ораоргореориорморооруорыоряос осаосиоскослосмосносоосп" +
        "остосьот отаотвотеотиоткотмотнотоотпотротсотяофоохоохроцеочеочиочкочночточьошеошиошлошоою оялпалпам" +
        "панпаппарпаспаупенперпеспилпирписпитпишплаплеплопо повпогподпожпозпоипокполпомпонпоппорпоспотпочпоя" +
        "прапреприпропряпулпуспутпытпьюпятра рабраврадражразралрамранрасратрашрвердире ребреврегредрежрезрек" +
        "релремренрепресретречрешржири ривридрийрикрилримринрисритрифричрияркаркормармирнернорнуро роброврог" +
        "родроерожроиройрокролромронропросротрофрохрочрошрриртартертиру ругрудружрузрукрусры рыврыйрылрытрь " +
        "рьтрядса салсамсвесвосвясдесе себсегсейсекселсемсерсетси сидсилсисситскаскискоскрсласлеслислослуслы" +
        "смесмоснаснеснисносо собсовсогсолсомсоосохспаспесписпоспрсрасскст стаствстестистнстострстустьсцесче" +
        "сь сьмся та тавтаетайтакталтамтантартаттаютватветвитвотвуте тебтектелтемтентептертести тивтиктилтим" +
        "титтихтиштклткртметнотныто тобтовтогтожтойтолтомтонтортотточтоятпртратретритротрутсттсятт ту туптур" +
        "тутты ть тьстя увеувиувсуг угаугиугоудаудеудиуднудуудьуетужеужиужнузыуйтук укаул улаулиулсульумауме" +
        "уп упаупиуриустут утиутрутьухоучаучеучиучшушаушкушнущеую ующфайфонфорфотхархвахо ходхорхотхраца це " +
        "ценциицияцы чаечайчалчасчатчаюче чегчелчемченчерчесчетчи чивчикчилчисчитчкачночнычточу чувчь ша шаг" +
        "шалше шегшелшемшенши шившиншитшкошлошнишо шу шь ще щенываые ый ык ыкаыклыкуыл ылаылиылоым ымиыпоыра" +
        "ыслыстытаытьых ычнышаькаькиькоьниьноьныьсяьтеьшеью ьютья экрэллэтаэтиэтоюдаюсьют ютеютсючаючеючиющи" +
        "яд яетяжеязаязыял ялаялиямияркяснят ятиятнять"

    private const val TK =
        " a  ad ag ah ai ak al an ar as at aw az aç aý aş ba be bi bl bo bu by bä bö cl co da de di do du dy" +
        " dä dö dü e  ed ej ek el em en er et eý eş fa fi fo ga ge gi go gr gu gy gö gü ha he hi ho hy hä i " +
        " ib ik il im in iç iý iň iş ja je jo jü ka ke ki ko ky kö ma mb me mi mo mu my mä mö mü na nj no nu" +
        " nä of ok ol om on ot oý pa pc pe pi po pr pu ra re ru sa se si so ss st su sy sö sü ta te to tu tä" +
        " tö tü ug ul un uz uç uý vp wa we wi y  yg yn ys yz za äd äh ça çe çy çä çö öw öz öç öý öň üs üç üý" +
        " ýa ýe ýi ýo ýy ýö ýü şa şe şo şu şöabaabrabuabyabşad adaadladmaduadyadýag agaagdaglagtagyagşahaahs" +
        "ahyai ailak akaakdaklakmaktakyakçal alaaldalgalkallalmaltalyalýalňam amaamdamlammamyan anaandanganl" +
        "anmanyanýap apdaplapyar araardareariarkarlarmaroarsartaryarzarýas asaaslasmassasyat ataatdatlatmatn" +
        "atoatyaudauşaw awaawtawuawyaz azdazgazlazmazyaç açaaçmaçyaçýaý aýaaýdaýlaýmaýnaýraýsaýtaýyaýýaň aňl" +
        "aňyaş aşaaşgaşkaşlaşyaşýba bagbalbarbasbatbaşbe begbekbelberbesbetbeýbilbirbizblubolboýboşbrybu buk" +
        "bulbuýby byňbäşbölbütbşyclaclicodcomda dagdakdaldandardatdaýdaşde deddeldenderdi digdikdildimdiodip" +
        "dirdisdiýdiňdlydmidogdokdoldowdrodumdurdusduýduşdy dygdyjdykdyldymdyndypdyrdyňdäldördöwdüwdüzdüşdýa" +
        "dýäed edeediedýefoeg egiegsejeek ekeekiekreksekuel eldeleelgeliellelýem emaemeemiemmemoen enaenbend" +
        "eneenienjenlenmentenýepdepeer erdereerierjerlermernerserterwerýes eseesieslesmet etdeteetietmetoetr" +
        "etsez ezeezieçdeçieýaeýdeýleýäeýýeň eňieňňeşdeşgeşifaýfi fiňflaflefonga gabgadgalgamgangapgargatgaç" +
        "gaýgdage gelgergetgezgeçgi gijgingirgizglaglegluglygoogowgoýgoşgragrigsagsegt gtygulgurgutguýgy gyl" +
        "gyngyrgysgyçgyňgyşgörgötgözgöçgülgüngürgüýhabhakhalhanhashathawhaýhbehemhepherhiçhlehlihowhsyhyphyz" +
        "häzibeibiid ideidiidýif ifiifligiigrijeijiijäik ikdikiiklikril ildileiliilkilmiloilýim imeimiin ina" +
        "indineiniinjinlintinuinçionip ir irdireiriirlirmirnirýisiistitmix iz izdizeiziizlizmiç iýaiýeiýiiýu" +
        "iň iňeiňiiňliş işeişiişjişlja jamjanjaňjesjeňji jimjirjogjy jübka kabkalkamkankarkaýkdakdekdikenkes" +
        "ketkezki kidkilkimkinkirkiskitkizkjaklaklekliklykläkmakmekmykodkomkrakroksikstktikunkuzkwaky kykkyr" +
        "kçykömköpla ladlaglaklamlanlaplarlatlaulawlaýlaňlaşldaldildyle ledleflegleklellemlenlerletleýleşlga" +
        "lgyli ligliklinlipliňlkillallellillylmalmelomlsalsulsylt ltmltyludluelumluplutluňly lyglyklyllymlyn" +
        "lyplyňläpläňlümlýalýelýälňyma madmagmaimakmalmanmarmasmatmazmaýmaňmaşmb mdame medmegmekmelmenmermes" +
        "metmezmeýmeşmi mikminmiňmişmkimlamlymmammemnimodmokmosmpýmugmukmunmy mynmysmyňmyşmä mägmähmänmöhmüm" +
        "na nabnagnalnamnannarnatnaunawnaşnbendandendindrndyne nednemnennernetngyni niknilnisnixniňnjanjinla" +
        "nlenlinlynmanmens nt ntdntenusnutnuňny nymnynnyňnyşnämnäçnçançinýanýäod odeoflofoogaoglogrogsoguoid" +
        "ok okaokuol olaoldollolmolsoluolyolýomeomnompon onaondoneonlonsonuonyoogootor oraoskothotuowaowyoz " +
        "ozuoçtoýaoýuoýýoň oňkoňroş oşupanparpc pdapdepdype penperpespeýpikplapn pozpoçpropsipulpykpylpýura " +
        "radragrakralramranraprarrasratrazraňraşrdarderdirdyre redrekrenrerresretreýri rifrikrilrimrinripriý" +
        "riňrişrjirk rkarkerkmrkyrlarlerlirlyrlärmarmermirmyrmärnarnero rofrogroirolrrürsirsyrt rtdrtirtyrug" +
        "rukrusrwery rydryhrylrymrynrypryňryşrä ränräprülrünrüňrýarýäsa sabsadsagsaksalsansapsatsazsaýsaňse " +
        "segsekselsensersessgasi sinsizsiýsiňskwslaslismasorsowsoňssassessyst strstüsunsursuzsy syksynsypsyz" +
        "syňsöhsözsüýta tabtadtagtaktaltamtantaptartastaýtdatdetditektelterteňtgeth ti tiktiptirtiwtlatlytma" +
        "tmetmitmytnato togtootortr tratrdtsitukturtuttuzty tydtyntyrtyýtyňtäztöltüntürtýaudaudeuetugrugsuk " +
        "ukdukjuklul ulauldulguluulyumaun untunuunyunçup ur uraurnuruus usgusuusyut utautduteutlutmutuuw uz " +
        "uzauzduzyuýauýguýmuýruň uşnuşuuşyvpnwa wadwagwamwanwe werwi wlewmewrawrewrüwtowy ydaygaygtygyyjyyk " +
        "ykaykdyklylayldylmylyylýym ymlymyyn ynayndynmynyyp yr yrayrdyrkyrlyrmyryysaysgyssysyyz yzayzdyzmyzy" +
        "yç yýayň yňyyş yşayşdyşlyşyza zakzalzanzarzatzdazdezdyze zedzekzelzgyzi zilzirziňzlazlezlizmazmizul" +
        "zy zylzynzyňzümzünzüňzýaädiägeägiählähräk äkläl äm ämeän ändäniäp äpsär ärdäriäzeäziäçeäň äňiäş ça " +
        "çagçalçarçatçdiçe çençepçi çilçinçirçmaçmeçtaçykçylçynçyňçägçäkçükçürçýaöhböhlöleölüömeöneöp ördöre" +
        "örkörtöräörüöteöwröz öziözlözüöçüöň öňkübüük üklüliüm ümiümkün ündüniünlünüünýüriürkürlürrüstüwmüz " +
        "üzüüç üçiüýjüýtüýşüň üşüýa ýabýadýagýalýamýanýapýarýasýatýazýdaýduýdyýedýenýerýetýguýigýipýiňýjiýl " +
        "ýlaýleýlyýmaýmeýn ýnaýokýolýraýruýryýsaýtaýtgýtmýulýunýutýy ýygýylýynýyrýyşýämýänýärýönýörýükýüzýýa" +
        "ýýäňa ňe ňizňkiňkyňlaňleňraňyzňyşňňeşahşakşanşarşdaşdişe şemşenşeýşgaşguşi şidşitşjeşlaşleşlyşmaşni" +
        "şolşonşu şulşuşşy şygşykşylşynşyrşyňşöhşünşýa"
}
