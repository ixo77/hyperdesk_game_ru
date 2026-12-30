package dev.hyperdesk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.hyperdesk.shell.ShellClient
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

object Sys {
    private val FLAGS = listOf("force_desktop_mode_on_external_displays", "enable_freeform_support", "force_resizable_activities")
    private const val SERVICE = "dev.hyperdesk/dev.hyperdesk.DeskService"

    fun canWrite(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun flagsOn(ctx: Context) = FLAGS.all { Settings.Global.getInt(ctx.contentResolver, it, 0) == 1 }

    fun enableFlags(ctx: Context) = FLAGS.forEach { Settings.Global.putInt(ctx.contentResolver, it, 1) }

    fun serviceOn(ctx: Context) =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').any { it.startsWith("dev.hyperdesk/") }

    fun enableService(ctx: Context) {
        val cr = ctx.contentResolver
        val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (cur.isEmpty()) SERVICE else "$cur:$SERVICE")
        Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /**
     * HyperOS kills the app when it is swiped away from recents (or by "clear all"), and Android then lists the
     * taskbar service as crashed without starting it again. If the service is switched on but not running,
     * switch it off and on, which makes the system bind it afresh.
     */
    fun ensureServiceBound(ctx: Context) {
        val app = ctx.applicationContext
        if (!canWrite(app) || !serviceOn(app) || DeskService.instance != null) return
        val cr = app.contentResolver
        val others = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotEmpty() && !it.startsWith("dev.hyperdesk/") }.joinToString(":")
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (others.isEmpty()) SERVICE else "$others:$SERVICE")
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }, 700)
    }

    fun devOptionsOn(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    fun wifiConnected(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    fun open(ctx: Context, action: String) {
        try { ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    fun monitor(ctx: Context): Display? = ctx.getSystemService(DisplayManager::class.java).displays
        .firstOrNull { it.displayId != 0 && it.flags and Display.FLAG_PRESENTATION != 0 }
}

class MainActivity : ComponentActivity() {
    private var showGuide by mutableStateOf(false)
    private val askNotifications = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        // With or without the permission the service runs; without it the code is typed in the app instead.
        PairingService.start(this)
        Sys.open(this, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    }

    /** Start pairing: a notification takes the code while the system's pairing dialog stays open. */
    private fun startPairing() {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            PairingService.start(this)
            Sys.open(this, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        } else {
            askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    private var onPhotoPicked: (() -> Unit)? = null
    private val pickPhoto = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { input -> Wallpaper.photo.outputStream().use { input.copyTo(it) } }
                Prefs.wallpaper = -1
                DeskService.instance?.desk?.decor?.reloadWallpaper()
                onPhotoPicked?.invoke()
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.decorView.postDelayed({ Sys.ensureServiceBound(this) }, 2500)
        // Someone who already has everything working does not need the guide.
        if (!Prefs.onboarded && Sys.canWrite(this) && Sys.flagsOn(this) && Sys.serviceOn(this) && ShellClient.connected) Prefs.onboarded = true
        // Installs from before pairing was recorded: find out quietly whether we are already paired.
        if (!Prefs.paired) Adb.probe(this)
        showGuide = !Prefs.onboarded || intent.getBooleanExtra("guide", false)
        setContent { DeskTheme { if (showGuide) SetupGuide() else SettingsScreen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("guide", false)) showGuide = true
    }

    override fun onStart() {
        super.onStart()
        Adb.watchPairingPort(this)
    }

    override fun onStop() {
        Adb.stopWatching(this)
        super.onStop()
    }

    @Composable
    private fun SettingsScreen() {
        var flags by remember { mutableStateOf(Sys.flagsOn(this)) }
        var service by remember { mutableStateOf(Sys.serviceOn(this)) }
        var helper by remember { mutableStateOf(ShellClient.connected) }
        var running by remember { mutableStateOf(DeskService.instance != null) }
        var monitor by remember { mutableStateOf<String?>(null) }
        var autoMouse by remember { mutableStateOf(Prefs.autoMouse) }
        var panelOff by remember { mutableStateOf(Prefs.panelOff) }
        var wallpaper by remember { mutableStateOf(Prefs.wallpaper) }
        var scale by remember { mutableStateOf(Prefs.scale) }
        var accent by remember { mutableStateOf(Prefs.accent) }
        var taskbarLeft by remember { mutableStateOf(Prefs.taskbarLeft) }
        var dockDnd by remember { mutableStateOf(Prefs.dockDnd) }
        var photoVersion by remember { mutableStateOf(0) }
        onPhotoPicked = { wallpaper = -1; photoVersion++ }
        val photoPreview = remember(photoVersion) { if (Wallpaper.photo.exists()) Wallpaper.render(480, 200, -1).asImageBitmap() else null }
        var autoTouchpad by remember { mutableStateOf(Prefs.autoTouchpad) }
        var autoKeyboard by remember { mutableStateOf(Prefs.autoKeyboard) }
        var notifications by remember { mutableStateOf(Prefs.notifications) }
        var modes by remember { mutableStateOf(Prefs.launchModes()) }
        var bigMode by remember { mutableStateOf(Prefs.bigscreen) }
        var catTick by remember { mutableStateOf(0) }
        var fsQuery by remember { mutableStateOf("") }
        var catQuery by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { Apps.load(this@MainActivity) }
        var showPair by remember { mutableStateOf(false) }
        var code by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("") }
        val canWrite = Sys.canWrite(this)

        LaunchedEffect(Unit) {
            while (true) {
                // Assign only on change: a new String every tick invalidates the whole screen even when idle.
                val f = Sys.flagsOn(this@MainActivity)
                if (f != flags) flags = f
                val sv = Sys.serviceOn(this@MainActivity)
                if (sv != service) service = sv
                val mo = Sys.monitor(this@MainActivity)?.let { d -> "${d.name} · ${d.mode.physicalWidth}×${d.mode.physicalHeight}" }
                if (mo != monitor) monitor = mo
                val h = ShellClient.connected
                if (h != helper) helper = h
                val r = DeskService.instance != null
                if (r != running) running = r
                delay(1000)
            }
        }
        // Android picks a new pairing port every time its pairing dialog opens; fill it in when we see it.
        LaunchedEffect(Adb.pairingPort) { if (Adb.pairingPort > 0) { port = Adb.pairingPort.toString(); showPair = true } }
        LaunchedEffect(Adb.status) { if (Adb.status.startsWith("Нет сопряжения")) showPair = true }

        Box(Modifier.fillMaxSize().background(Color(0xFF0D0F12)).systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label("HyperDesk", 28.sp, C.text, FontWeight.SemiBold)
                        Label("Рабочий стол на вашем внешнем мониторе", 14.sp, C.dim)
                    }
                    Pill("Руководство по настройке") { showGuide = true }
                    Spacer(Modifier.width(10.dp))
                    val ready = monitor != null && flags && service && running && helper
                    Box(
                        Modifier.clip(CircleShape).background(if (ready) Color(0x334ADE80) else C.field).padding(horizontal = 12.dp, vertical = 6.dp),
                    ) { Label(if (ready) "Работает" else if (monitor == null) "Нет монитора" else "Нужна настройка", 12.sp, if (ready) C.ok else C.dim, FontWeight.Medium) }
                }

                Card("Состояние") {
                    StatusRow("Монитор", monitor ?: "Не подключён", monitor != null)
                    StatusRow("Режим рабочего стола", if (flags) "Включён" else "Выключен", flags) {
                        if (!flags && canWrite) Pill("Включить", accent = true) { Sys.enableFlags(this@MainActivity); flags = Sys.flagsOn(this@MainActivity) }
                    }
                    // "On" in Android's settings is not the same as actually running: check the live service too.
                    val live = service && running
                    StatusRow("Служба панели задач", if (live) "Запущена" else if (service) "Включена, но не запущена" else "Выключена", live) {
                        if (!live) Pill(if (service && canWrite) "Перезапустить" else if (canWrite) "Включить" else "Открыть настройки", accent = true) {
                            when {
                                service && canWrite -> Sys.ensureServiceBound(this@MainActivity)
                                canWrite -> Sys.enableService(this@MainActivity)
                                else -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        }
                    }
                    StatusRow("Помощник окон", if (helper) "Подключён" else if (Adb.working) "Запускается…" else "Не запущен", helper) {
                        if (!helper && !Adb.working) Pill("Запустить", accent = true) { Adb.start(this@MainActivity) }
                    }
                    if (!helper) {
                        Label(
                            "Помощник перемещает, изменяет размер и закрывает окна и удерживает курсор на мониторе. HyperDesk запускает его через " +
                                "собственную беспроводную отладку телефона, поэтому компьютер не нужен. Нужны Wi-Fi и одноразовое сопряжение.",
                            13.sp, C.dim, maxLines = 5,
                        )
                    }
                    if (Adb.status.isNotEmpty() && !helper) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                    if (!helper && (showPair || Adb.pairingPort > 0)) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF0B0C0E)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Label("Одноразовое сопряжение", 14.sp, C.text, FontWeight.Medium)
                            Label(
                                "1. Откройте «Параметры разработчика» → «Беспроводная отладка» → «Сопряжение устройства с кодом сопряжения» и оставьте этот диалог открытым " +
                                    "(используйте разделённый экран, плавающее окно или второй дисплей).\n2. Введите шестизначный код здесь. Порт заполнится автоматически.",
                                13.sp, C.dim, maxLines = 6,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Field(code, "Код сопряжения", Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                                Field(port, "Порт", Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                                Pill("Сопрячь", accent = code.length == 6 && port.isNotEmpty()) {
                                    val p = port.toIntOrNull()
                                    if (code.length == 6 && p != null) Adb.pair(this@MainActivity, p, code)
                                }
                            }
                            Pill("Открыть параметры разработчика") {
                                try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                            }
                        }
                    } else if (!helper) {
                        Pill("Сопряжение через беспроводную отладку") { showPair = true }
                    }
                    val incomplete = !canWrite || !flags || !(service && running) || !helper
                    if (incomplete && Prefs.paired && !Adb.working) {
                        Pill("Завершить настройку", accent = true) { Adb.provision(this@MainActivity) }
                    } else if (!canWrite && !Prefs.paired) {
                        Label("HyperDesk ещё не настроен. Руководство по настройке сделает это за три шага — без компьютера.", 13.sp, C.dim, maxLines = 3)
                        Pill("Открыть руководство", accent = true) { showGuide = true }
                    }
                }

                Card("Обои") {
                    val previews = remember { Wallpaper.names.indices.map { Wallpaper.render(480, 200, it).asImageBitmap() } }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Wallpaper.names.forEachIndexed { i, name ->
                            val sel = wallpaper == i
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                Modifier.weight(1f).mouseClick {
                                    wallpaper = i
                                    Prefs.wallpaper = i
                                    DeskService.instance?.desk?.decor?.reloadWallpaper()
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Image(
                                    previews[i], name,
                                    Modifier.fillMaxWidth().aspectRatio(2.4f).clip(shape).border(2.dp, if (sel) C.accent else C.stroke, shape),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                )
                                Label(name, 12.sp, if (sel) C.text else C.dim, if (sel) FontWeight.Medium else FontWeight.Normal)
                            }
                        }
                    }
                }

                Card("Дисплей") {
                    Label("Размер интерфейса на мониторе", 15.sp, C.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (v in listOf(85, 100, 115, 130, 150)) {
                            Pill("$v%", accent = scale == v) {
                                scale = v
                                Prefs.scale = v
                                DeskService.instance?.desk?.applyScale()
                            }
                        }
                    }
                    Label("Крупный размер увеличивает текст и элементы управления во всех приложениях на мониторе. Нужен помощник окон.", 13.sp, C.dim, maxLines = 3)
                }

                Card("Телефон как тачпад") {
                    Label("Использовать экран телефона как тачпад и клавиатуру для монитора, когда мышь не подключена.", 13.sp, C.dim, maxLines = 3)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Открыть тачпад", accent = true) { TouchpadActivity.open(this@MainActivity) }
                    }
                    Toggle("Открывать автоматически", "Когда монитор подключён, а мышь не найдена.", autoTouchpad) {
                        autoTouchpad = it; Prefs.autoTouchpad = it
                    }
                    Toggle("Клавиатура по запросу", "По умолчанию выключено: при выборе текстового поля на мониторе появится клавиатура телефона, если внешняя клавиатура не подключена.", autoKeyboard) {
                        autoKeyboard = it; Prefs.autoKeyboard = it
                    }
                }

                Card("Оформление") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val shape = RoundedCornerShape(12.dp)
                        Box(Modifier.width(150.dp).aspectRatio(2.4f).clip(shape).background(C.field).border(2.dp, if (wallpaper == -1) C.accent else C.stroke, shape)
                            .mouseClick { if (photoPreview != null && wallpaper != -1) { wallpaper = -1; Prefs.wallpaper = -1; DeskService.instance?.desk?.decor?.reloadWallpaper() } else pickPhoto.launch("image/*") },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (photoPreview != null) Image(photoPreview, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            else Label("Ваше фото", 12.sp, C.dim)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label("Использовать свою картинку в качестве обоев", 15.sp, C.text, maxLines = 2)
                            Pill(if (photoPreview != null) "Выбрать другое фото" else "Выбрать фото") { pickPhoto.launch("image/*") }
                        }
                    }
                    Label("Акцентный цвет", 15.sp, C.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        C.accents.forEach { a ->
                            val sel = accent == a
                            Box(
                                Modifier.size(34.dp).clip(CircleShape).background(Color(a)).border(3.dp, if (sel) Color.White else Color.Transparent, CircleShape)
                                    .mouseClick {
                                        accent = a
                                        Prefs.accent = a
                                        C.load()
                                        DeskService.instance?.desk?.decor?.reloadWallpaper()
                                    },
                            )
                        }
                    }
                    Toggle("Панель задач слева", "Кнопка «Пуск» и приложения у левого края, а не по центру.", taskbarLeft) {
                        taskbarLeft = it; Prefs.taskbarLeft = it
                        DeskService.instance?.desk?.taskbarLeft = it
                    }
                }

                Card("Поведение") {
                    Toggle("Не беспокоить при подключении", "Заглушает телефон, пока подключён монитор, и снимает заглушку при отключении.", dockDnd) {
                        dockDnd = it; Prefs.dockDnd = it
                        DeskService.instance?.desk?.applyDockDnd()
                    }
                    Toggle("Показывать уведомления на мониторе", "Карточка в правом верхнем углу при появлении уведомления и список в быстрых настройках.", notifications) {
                        notifications = it; Prefs.notifications = it
                    }
                    Toggle("Держать курсор на мониторе", "Привязывать внешние мыши и тачпады к монитору, пока он подключён.", autoMouse) {
                        autoMouse = it; Prefs.autoMouse = it
                        ShellClient.request("mouse", if (it) Sys.monitor(this@MainActivity)?.displayId ?: -1 else -1)
                    }
                    Toggle("Выключать экран телефона при подключении", "Монитор продолжит работать. Чтобы вернуть экран телефона, нажмите кнопку питания.", panelOff) {
                        panelOff = it; Prefs.panelOff = it
                    }
                }

                Card("Режим приставки") {
                    Label(
                        "Большой экран вместо рабочего стола: сетка приложений, категории, избранное и «Продолжить». " +
                            "Управление с геймпада: A — запуск, B — назад, X — переключатель приложений, Y — закрыть, " +
                            "LB/RB — категории, Start — настройки приложения, Guide — меню. " +
                            "Приложение запускается в выбранном для него режиме (см. ниже).",
                        13.sp, C.dim, maxLines = 6,
                    )
                    Toggle("Включить режим приставки", "При подключении монитора сразу открывается лаунчер приставки. " +
                        "Выйти в обычный рабочий стол — в меню Guide или кнопкой B на главном экране.", bigMode) { on ->
                        bigMode = on
                        Prefs.bigscreen = on
                        DeskService.instance?.desk?.let { if (on) it.showBig() else it.exitBigMode() }
                    }
                    if (bigMode) {
                        @Suppress("UNUSED_VARIABLE") val ct = catTick
                        Label("Категория приложения в режиме приставки", 15.sp, C.text)
                        val catOptions = remember(catTick) {
                            listOf("" to "Без категории") + (Big.base + Big.userCats()).filter { it.id != "all" && it.id != "fav" }.map { it.id to it.name }
                        }
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.field).padding(horizontal = 12.dp, vertical = 11.dp)) {
                            if (catQuery.isEmpty()) Label("Поиск приложения", 14.sp, C.dim)
                            BasicTextField(
                                catQuery, { catQuery = it }, Modifier.fillMaxWidth(), singleLine = true,
                                textStyle = TextStyle(color = C.text, fontSize = 14.sp),
                                cursorBrush = SolidColor(C.accent),
                            )
                        }
                        val catShown = remember(catQuery, Apps.all.size) {
                            if (catQuery.isBlank()) Apps.all else Apps.all.filter {
                                it.label.contains(catQuery.trim(), ignoreCase = true) || it.pkg.contains(catQuery.trim(), ignoreCase = true)
                            }
                        }
                        if (catShown.isEmpty()) {
                            Label(if (Apps.all.isEmpty()) "Загружаем список приложений…" else "Ничего не найдено", 13.sp, C.dim)
                        } else LazyColumn(Modifier.height(240.dp)) {
                            items(catShown, key = { it.pkg }) { app ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Image(app.icon, null, Modifier.size(28.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Label(app.label, 14.sp, C.text, modifier = Modifier.weight(1f), maxLines = 1)
                                    PickDropdown(Prefs.category(app.pkg), catOptions) { code ->
                                        Prefs.setCategory(app.pkg, code)
                                        catTick++
                                    }
                                }
                            }
                        }
                    }
                }

                Card("Режим запуска приложений") {
                    Label(
                        "Выбери, как приложения из списка открываются на мониторе. Полный экран забирает себе весь монитор (панель задач и системная навигация скрыты); " +
                            "мягкий полный экран — так же, но навигация телефона не трогается (для игр и капризных приложений); " +
                            "развёрнутое окно занимает рабочую область (панель задач видна).",
                        13.sp, C.dim, maxLines = 5,
                    )
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.field).padding(horizontal = 12.dp, vertical = 11.dp)) {
                        if (fsQuery.isEmpty()) Label("Поиск приложения", 14.sp, C.dim)
                        BasicTextField(
                            fsQuery, { fsQuery = it }, Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = TextStyle(color = C.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(C.accent),
                        )
                    }
                    val shown = remember(fsQuery, Apps.all.size) {
                        if (fsQuery.isBlank()) Apps.all else Apps.all.filter {
                            it.label.contains(fsQuery.trim(), ignoreCase = true) || it.pkg.contains(fsQuery.trim(), ignoreCase = true)
                        }
                    }
                    if (shown.isEmpty()) {
                        Label(if (Apps.all.isEmpty()) "Загружаем список приложений…" else "Ничего не найдено", 13.sp, C.dim)
                    } else {
                        LazyColumn(Modifier.height(320.dp)) {
                            items(shown, key = { it.pkg }) { app ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Image(app.icon, null, Modifier.size(30.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Label(app.label, 14.sp, C.text, modifier = Modifier.weight(1f), maxLines = 1)
                                    ModeDropdown(modes[app.pkg] ?: "") { code ->
                                        Prefs.setLaunchMode(app.pkg, code)
                                        modes = if (code.isEmpty()) modes - app.pkg else modes + (app.pkg to code)
                                        // Leaving a full-screen mode while the app holds the monitor gives the monitor back right away.
                                        if (code != "fs" && code != "soft") {
                                            DeskService.instance?.desk?.let { d ->
                                                if (d.tasks.any { it.pkg == app.pkg && d.isFullscreen(it.id) }) d.exitFullscreen()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Card("Горячие клавиши") {
                    Shortcut("Meta", "Открыть или закрыть меню «Пуск»")
                    Shortcut("Alt + Tab", "Переключение между окнами")
                    Shortcut("Meta + 1 … 9", "Открыть или переключиться на приложение с панели задач")
                    Shortcut("Meta + ← / →", "Прикрепить окно к левой или правой половине")
                    Shortcut("Meta + ↑ / ↓", "Развернуть или восстановить / свернуть")
                    Shortcut("Meta + F  or  F11", "Полный экран для текущего окна")
                    Shortcut("Meta + D", "Показать рабочий стол")
                    Shortcut("Meta + A", "Быстрые настройки")
                    Shortcut("Meta + Shift + S", "Снимок экрана монитора")
                    Shortcut("Alt + F4", "Закрыть окно")
                }

                Card("Мышь") {
                    Shortcut("Перетаскивание за заголовок", "Перемещение; к краю или углу — прикрепить, к верхнему краю — развернуть")
                    Shortcut("Двойной клик по заголовку", "Развернуть или восстановить")
                    Shortcut("Перетаскивание за края", "Изменить размер")
                    Shortcut("Правый клик по заголовку", "Меню окна со всеми вариантами прикрепления")
                    Shortcut("Правый клик по значку", "Параметры окна и закрепления")
                    Shortcut("Клик колесом по значку", "Закрыть все окна приложения")
                }

                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label("HyperDesk ${BuildConfig.VERSION_NAME}", 12.sp, C.dim, modifier = Modifier.weight(1f))
                    HoverBox(Modifier.height(30.dp), onClick = {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/${BuildConfig.REPO}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) {}
                    }) { Label("github.com/${BuildConfig.REPO}", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp)) }
                }
            }
        }
    }

    // ---------------------------------------------------------------- first-run setup guide

    @Composable
    private fun SetupGuide() {
        var step by remember { mutableStateOf(0) }
        var canWrite by remember { mutableStateOf(Sys.canWrite(this)) }
        var flags by remember { mutableStateOf(Sys.flagsOn(this)) }
        var service by remember { mutableStateOf(Sys.serviceOn(this) && DeskService.instance != null) }
        var helper by remember { mutableStateOf(ShellClient.connected) }
        var monitor by remember { mutableStateOf(Sys.monitor(this) != null) }
        var devOptions by remember { mutableStateOf(Sys.devOptionsOn(this)) }
        var wifi by remember { mutableStateOf(Sys.wifiConnected(this)) }
        var wireless by remember { mutableStateOf(Adb.wirelessOn(this)) }
        var paired by remember { mutableStateOf(Prefs.paired) }
        var code by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("") }
        var manual by remember { mutableStateOf(false) }
        var computer by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            while (true) {
                canWrite = Sys.canWrite(this@MainActivity)
                flags = Sys.flagsOn(this@MainActivity)
                service = Sys.serviceOn(this@MainActivity) && DeskService.instance != null
                helper = ShellClient.connected
                monitor = Sys.monitor(this@MainActivity) != null
                devOptions = Sys.devOptionsOn(this@MainActivity)
                wifi = Sys.wifiConnected(this@MainActivity)
                wireless = Adb.wirelessOn(this@MainActivity)
                paired = Prefs.paired
                delay(700)
            }
        }
        LaunchedEffect(Adb.pairingPort) { if (Adb.pairingPort > 0) port = Adb.pairingPort.toString() }

        val all = canWrite && flags && service && helper
        val titles = listOf("Знакомство", "Беспроводная отладка", "Сопряжение", "Завершение")
        val done = listOf(true, (devOptions && wireless) || paired || all, paired || all, all)
        fun finish() { Prefs.onboarded = true; showGuide = false }
        // Pairing succeeded (here or from the notification): move on to the last step by itself.
        LaunchedEffect(paired) { if (paired && step == 2) step = 3 }

        Box(Modifier.fillMaxSize().background(Color(0xFF0D0F12)).systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(22.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    titles.indices.forEach { i ->
                        Box(
                            Modifier.weight(1f).height(4.dp).clip(CircleShape)
                                .background(if (i == step) C.accent else if (i < step && done[i]) C.ok else if (i < step) C.dim else C.field),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Шаг ${step + 1} из ${titles.size}", 12.sp, C.dim, modifier = Modifier.weight(1f))
                    HoverBox(Modifier.height(30.dp), onClick = { finish() }) { Label("Пропустить настройку", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp)) }
                }
                Spacer(Modifier.height(18.dp))

                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (step) {
                        0 -> {
                            GuideTitle("Добро пожаловать в HyperDesk", "Превращает внешний монитор в рабочий стол: перемещаемые и изменяемые окна, панель задач, меню «Пуск» и горячие клавиши.")
                            GuideCard {
                                Bullet("Монитор, подключённый к порту USB-C телефона — напрямую или через док-станцию.")
                                Bullet("Мышь и клавиатура не обязательны: без них телефон станет тачпадом и клавиатурой.")
                                Bullet("Wi-Fi — для настройки и после каждой перезагрузки телефона. Компьютер не нужен.")
                            }
                            Label("Настройка состоит из трёх коротких шагов прямо на телефоне: включите беспроводную отладку, введите один код — остальное HyperDesk сделает сам.", 14.sp, C.dim, maxLines = 5)
                        }
                        1 -> {
                            GuideTitle("Включите беспроводную отладку", "HyperDesk настраивается через собственное отладочное соединение телефона. Ничего не покидает телефон.")
                            GuideCard {
                                GuideStatus(devOptions, "Параметры разработчика разблокированы", "Параметры разработчика заблокированы")
                                if (!devOptions) {
                                    Label("Откройте «О телефоне» и семь раз нажмите «Версия ОС».", 13.sp, C.dim, maxLines = 3)
                                    Pill("Открыть «О телефоне»", accent = true) { Sys.open(this@MainActivity, Settings.ACTION_DEVICE_INFO_SETTINGS) }
                                }
                                GuideStatus(wifi, "Wi-Fi подключён", "Wi-Fi не подключён")
                                if (!wifi) Pill("Открыть настройки Wi-Fi") { Sys.open(this@MainActivity, Settings.ACTION_WIFI_SETTINGS) }
                                GuideStatus(wireless, "Беспроводная отладка включена", "Беспроводная отладка выключена")
                                if (!wireless && devOptions) {
                                    Label("В параметрах разработчика включите «Беспроводная отладка» и разрешите её для этой сети.", 13.sp, C.dim, maxLines = 3)
                                    Pill("Открыть параметры разработчика", accent = true) { Sys.open(this@MainActivity, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
                                }
                            }
                            if (paired) Label("Уже сопряжено — теперь HyperDesk сможет сам включать беспроводную отладку.", 13.sp, C.dim, maxLines = 3)
                        }
                        2 -> {
                            GuideTitle("Сопрягите HyperDesk с этим телефоном", "Один шестизначный код, вводится один раз. Больше это не понадобится.")
                            GuideStatus(paired, "Сопряжено", if (Adb.working) "Сопряжение…" else "Ещё не сопряжено")
                            if (!paired) {
                                GuideCard {
                                    Bullet("Нажмите кнопку ниже: откроются параметры разработчика и появится уведомление HyperDesk.")
                                    Bullet("Откройте «Беспроводная отладка» → «Сопряжение устройства с кодом сопряжения».")
                                    Bullet("Разверните шторку уведомлений и введите код в уведомлении HyperDesk. Диалог сопряжения оставьте открытым.")
                                    Pill("Начать сопряжение", accent = true) { startPairing() }
                                }
                                if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                                HoverBox(Modifier.height(34.dp), onClick = { manual = !manual }) {
                                    Label(if (manual) "Скрыть" else "Иначе введите код здесь", 13.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                                }
                                if (manual) GuideCard {
                                    Label("Держите диалог сопряжения видимым — в режиме разделённого экрана или плавающим окном. Порт заполнится автоматически.", 13.sp, C.dim, maxLines = 3)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Field(code, "Код сопряжения", Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                                        Field(port, "Порт", Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                                        Pill("Сопрячь", accent = code.length == 6 && port.isNotEmpty()) {
                                            val p = port.toIntOrNull()
                                            if (code.length == 6 && p != null) Adb.pair(this@MainActivity, p, code)
                                        }
                                    }
                                }
                                HoverBox(Modifier.height(34.dp), onClick = { computer = !computer }) {
                                    Label(if (computer) "Скрыть" else "Использовать компьютер", 13.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                                }
                                if (computer) GuideCard {
                                    Label("Подключив телефон к компьютеру с adb, один раз выполните эту команду. После этого HyperDesk сам включит режим рабочего стола и панель задач; помощник запускается скриптом scripts/start-helper.sh из репозитория HyperDesk.", 13.sp, C.dim, maxLines = 3)
                                    Code("adb shell pm grant dev.hyperdesk android.permission.WRITE_SECURE_SETTINGS")
                                }
                            }
                        }
                        else -> {
                            // Run the automatic part once on arriving here, if there is anything left to do.
                            LaunchedEffect(Unit) { if (!all && paired && !Adb.working) Adb.provision(this@MainActivity) }
                            GuideTitle(
                                if (all) "Всё готово" else if (Adb.working) "Завершаем" else "Почти готово",
                                if (all) "Подключите монитор — и на нём появится рабочий стол."
                                else if (Adb.working) "HyperDesk настраивается. Это займёт несколько секунд."
                                else "Что-то ещё не завершено. Попробуйте снова или вернитесь на шаг назад.",
                            )
                            GuideCard {
                                val live = Adb.steps
                                if (live.isNotEmpty() && !all) {
                                    live.forEach { st -> GuideStatus(st.state == 2, st.label, st.label + if (st.state == 1) " …" else if (st.state == 3) " — ошибка" else "") }
                                } else {
                                    GuideStatus(canWrite, "Разрешение на изменение настроек", "Разрешение на изменение настроек — отсутствует")
                                    GuideStatus(flags, "Режим рабочего стола", "Режим рабочего стола — выключен")
                                    GuideStatus(service, "Служба панели задач", "Служба панели задач — не запущена")
                                    GuideStatus(helper, "Помощник окон", "Помощник окон — не запущен")
                                }
                                GuideStatus(monitor, "Монитор подключён", "Монитор ещё не подключён")
                            }
                            if (!all && !Adb.working) {
                                if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 5)
                                if (Adb.needsSecurityToggle) GuideCard {
                                    Label("Ещё один переключатель на телефонах Xiaomi", 14.sp, C.text, FontWeight.Medium)
                                    Bullet("В параметрах разработчика включите «Отладка по USB (настройки безопасности)». Телефон попросит войти в аккаунт Mi и подтвердить три предупреждения.")
                                    Pill("Открыть параметры разработчика") { Sys.open(this@MainActivity, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
                                }
                                Pill(if (paired) "Повторить" else "Вернуться и выполнить сопряжение", accent = true) {
                                    if (paired) Adb.provision(this@MainActivity) else step = 2
                                }
                            }
                            if (all) {
                                GuideCard {
                                    Label("Чтобы не закрывалось", 14.sp, C.text, FontWeight.Medium)
                                    Bullet("HyperOS закрывает приложения, которые считает неактивными. Закрепите HyperDesk в списке недавних приложений и установите для него расход батареи «Без ограничений».")
                                    Pill("Открыть настройки приложения HyperDesk") {
                                        try {
                                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        } catch (_: Exception) {}
                                    }
                                }
                                GuideCard {
                                    Label("Полезно знать", 14.sp, C.text, FontWeight.Medium)
                                    Bullet("Meta открывает меню «Пуск», Alt+Tab переключает окна, Meta+F — полный экран.")
                                    Bullet("Перетащите заголовок к краю, чтобы прикрепить окно; правый клик — все варианты разметки.")
                                    Bullet("Нет мыши? Телефон превратится в тачпад при подключении монитора.")
                                    Bullet("После перезагрузки телефона понадобится Wi-Fi один раз — чтобы снова запустить помощник.")
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (step > 0) Pill("Назад") { step-- }
                    Spacer(Modifier.weight(1f))
                    val last = step == titles.size - 1
                    Pill(if (last) "Готово" else if (done[step]) "Далее" else "Пропустить шаг", accent = last || done[step]) {
                        if (last) finish() else step++
                    }
                }
            }
        }
    }

    @Composable
    private fun GuideTitle(title: String, body: String) {
        Label(title, 26.sp, C.text, FontWeight.SemiBold, maxLines = 2)
        Label(body, 15.sp, C.dim, maxLines = 8)
    }

    @Composable
    private fun GuideCard(content: @Composable () -> Unit) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.fillMaxWidth().clip(shape).background(Color(0xFF16191E)).border(1.dp, C.stroke, shape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }

    @Composable
    private fun GuideStatus(ok: Boolean, yes: String, no: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(if (ok) C.ok else C.field), contentAlignment = Alignment.Center) {
                if (ok) androidx.compose.foundation.Canvas(Modifier.size(11.dp)) {
                    val w = size.width
                    val h = size.height
                    val st = 2.dp.toPx()
                    drawLine(Color.Black, androidx.compose.ui.geometry.Offset(0f, h * 0.55f), androidx.compose.ui.geometry.Offset(w * 0.38f, h * 0.9f), st, androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(Color.Black, androidx.compose.ui.geometry.Offset(w * 0.38f, h * 0.9f), androidx.compose.ui.geometry.Offset(w, h * 0.1f), st, androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            Spacer(Modifier.width(12.dp))
            Label(if (ok) yes else no, 15.sp, if (ok) C.text else C.dim, if (ok) FontWeight.Medium else FontWeight.Normal, maxLines = 2)
        }
    }

    @Composable
    private fun Bullet(text: String) {
        Row {
            Box(Modifier.padding(top = 8.dp).size(5.dp).clip(CircleShape).background(C.dim))
            Spacer(Modifier.width(12.dp))
            Label(text, 14.sp, C.text, maxLines = 6)
        }
    }

    @Composable
    private fun Card(title: String, content: @Composable () -> Unit) {
        val shape = RoundedCornerShape(18.dp)
        Column(
            Modifier.fillMaxWidth().clip(shape).background(Color(0xFF16191E)).border(1.dp, C.stroke, shape).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(title.uppercase(), 11.sp, C.dim, FontWeight.SemiBold)
            content()
        }
    }

    @Composable
    private fun Field(value: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
        Box(modifier.clip(RoundedCornerShape(10.dp)).background(C.field).padding(horizontal = 12.dp, vertical = 11.dp)) {
            if (value.isEmpty()) Label(hint, 14.sp, C.dim)
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(C.accent), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }

    @Composable
    private fun StatusRow(title: String, value: String, ok: Boolean, action: (@Composable () -> Unit)? = null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) C.ok else C.dim))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Label(title, 15.sp, C.text)
                Label(value, 13.sp, C.dim)
            }
            action?.invoke()
        }
    }

    @Composable
    private fun Toggle(title: String, detail: String, value: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().mouseClick { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label(title, 15.sp, C.text)
                Label(detail, 13.sp, C.dim, maxLines = 3)
            }
            Spacer(Modifier.width(12.dp))
            val knob by animateDpAsState(if (value) 20.dp else 2.dp, label = "knob")
            Box(Modifier.size(44.dp, 26.dp).clip(CircleShape).background(if (value) C.accent else C.active)) {
                Box(Modifier.offset(x = knob, y = 2.dp).size(22.dp).clip(CircleShape).background(Color.White))
            }
        }
    }

    @Composable
    private fun Code(text: String) {
        SelectionContainer {
            androidx.compose.foundation.text.BasicText(
                text,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF0B0C0E)).padding(12.dp),
                TextStyle(color = C.text, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
            )
        }
    }

    @Composable
    private fun Shortcut(keys: String, what: String) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(150.dp)) {
                Box(Modifier.clip(RoundedCornerShape(6.dp)).background(C.field).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Label(keys, 12.sp, C.text, FontWeight.Medium)
                }
            }
            Label(what, 14.sp, C.dim, maxLines = 2)
        }
    }

    /** Launch-mode picker: the four modes in a dropdown, styled like the rest of the settings. */
    @Composable
    private fun ModeDropdown(current: String, onPick: (String) -> Unit) {
        PickDropdown(
            current,
            listOf(
                "" to "Обычное окно",
                "max" to "Развёрнутое",
                "fs" to "Полный экран",
                "soft" to "Мягкий полный экран",
            ),
            onPick,
        )
    }

    /** Generic dropdown: any (code, name) list, styled like the launch-mode picker. */
    @Composable
    private fun PickDropdown(current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
        var open by remember { mutableStateOf(false) }
        val label = options.firstOrNull { it.first == current }?.second ?: options.firstOrNull()?.second ?: ""
        val density = LocalDensity.current
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (current.isEmpty()) C.field else C.accent.copy(alpha = 0.16f))
                    .border(1.dp, if (current.isEmpty()) C.stroke else C.accent, RoundedCornerShape(8.dp))
                    .mouseClick(onClick = { open = !open })
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label(label, 12.sp, if (current.isEmpty()) C.dim else C.text, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Label("▾", 11.sp, C.dim)
            }
            if (open) {
                Popup(
                    popupPositionProvider = object : PopupPositionProvider {
                        override fun calculatePosition(
                            anchorBounds: IntRect,
                            windowSize: IntSize,
                            layoutDirection: LayoutDirection,
                            popupContentSize: IntSize,
                        ): IntOffset {
                            val d = density.density
                            val w = (200 * d).toInt()
                            val h = ((minOf(options.size, 7) * 38 + 10) * d).toInt()
                            val left = (anchorBounds.right - w).coerceIn(0, maxOf(0, windowSize.width - w))
                            val top = (anchorBounds.bottom + (6 * d).toInt()).coerceAtMost(maxOf(0, windowSize.height - h))
                            return IntOffset(left, top)
                        }
                    },
                    properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
                    onDismissRequest = { open = false },
                ) {
                    Column(
                        Modifier.width(200.dp).clip(RoundedCornerShape(10.dp)).background(C.surface)
                            .border(1.dp, C.stroke, RoundedCornerShape(10.dp)).padding(5.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        options.forEach { (code, name) ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp))
                                    .background(if (code == current) C.accent.copy(alpha = 0.18f) else Color.Transparent)
                                    .mouseClick(onClick = { open = false; onPick(code) })
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Label(name, 13.sp, if (code == current) C.accent else C.text, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
