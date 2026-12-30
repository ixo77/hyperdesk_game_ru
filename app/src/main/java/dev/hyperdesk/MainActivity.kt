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
        var lang by remember { mutableStateOf(Prefs.lang) }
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
        LaunchedEffect(Adb.status) { if (Adb.status.startsWith(Str.s("Not paired", "Нет сопряжения"))) showPair = true }

        Box(Modifier.fillMaxSize().background(Color(0xFF0D0F12)).systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label("HyperDesk", 28.sp, C.text, FontWeight.SemiBold)
                        Label(Str.s("A desktop on your external monitor",  "Рабочий стол на вашем внешнем мониторе"), 14.sp, C.dim)
                    }
                    Pill(Str.s("Setup guide", "Руководство по настройке")) { showGuide = true }
                    Spacer(Modifier.width(10.dp))
                    Pill("RU", accent = lang == "ru") { Prefs.lang = "ru"; lang = "ru" }
                    Spacer(Modifier.width(6.dp))
                    Pill("EN", accent = lang == "en") { Prefs.lang = "en"; lang = "en" }
                    Spacer(Modifier.width(10.dp))
                    val ready = monitor != null && flags && service && running && helper
                    Box(
                        Modifier.clip(CircleShape).background(if (ready) Color(0x334ADE80) else C.field).padding(horizontal = 12.dp, vertical = 6.dp),
                    ) { Label(if (ready) Str.s("Running",  "Работает") else if (monitor == null) Str.s("No monitor",  "Нет монитора") else Str.s("Setup needed",  "Нужна настройка"), 12.sp, if (ready) C.ok else C.dim, FontWeight.Medium) }
                }

                Card(Str.s("Status",  "Состояние")) {
                    StatusRow(Str.s("Monitor",  "Монитор"), monitor ?: Str.s("Not connected",  "Не подключён"), monitor != null)
                    StatusRow(Str.s("Desktop mode", "Режим рабочего стола"), if (flags) Str.s("On", "Включён") else Str.s("Off", "Выключен"), flags) {
                        if (!flags && canWrite) Pill(Str.s("Turn on",  "Включить"), accent = true) { Sys.enableFlags(this@MainActivity); flags = Sys.flagsOn(this@MainActivity) }
                    }
                    // "On" in Android's settings is not the same as actually running: check the live service too.
                    val live = service && running
                    StatusRow(Str.s("Taskbar service", "Служба панели задач"), if (live) Str.s("Running", "Запущена") else if (service) Str.s("On, but not running", "Включена, но не запущена") else Str.s("Off", "Выключена"), live) {
                        if (!live) Pill(if (service && canWrite) Str.s("Restart",  "Перезапустить") else if (canWrite) Str.s("Turn on",  "Включить") else Str.s("Open settings",  "Открыть настройки"), accent = true) {
                            when {
                                service && canWrite -> Sys.ensureServiceBound(this@MainActivity)
                                canWrite -> Sys.enableService(this@MainActivity)
                                else -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        }
                    }
                    StatusRow(Str.s("Window helper",  "Помощник окон"), if (helper) Str.s("Connected",  "Подключён") else if (Adb.working) Str.s("Starting…",  "Запускается…") else Str.s("Not running",  "Не запущен"), helper) {
                        if (!helper && !Adb.working) Pill(Str.s("Start",  "Запустить"), accent = true) { Adb.start(this@MainActivity) }
                    }
                    if (!helper) {
                        Label(
                            Str.s("The helper moves, resizes and closes windows and keeps the mouse on the monitor. HyperDesk starts it through ", "Помощник перемещает, изменяет размер и закрывает окна и удерживает курсор на мониторе. HyperDesk запускает его через ") +
                                Str.s("the phone's own Wireless debugging, so no computer is needed. It needs Wi-Fi, and pairing once.", "собственную беспроводную отладку телефона, поэтому компьютер не нужен. Нужны Wi-Fi и одноразовое сопряжение."),
                            13.sp, C.dim, maxLines = 5,
                        )
                    }
                    if (Adb.status.isNotEmpty() && !helper) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                    if (!helper && (showPair || Adb.pairingPort > 0)) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF0B0C0E)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Label(Str.s("Pair once",  "Одноразовое сопряжение"), 14.sp, C.text, FontWeight.Medium)
                            Label(
                                Str.s("1. Open Developer options → Wireless debugging → Pair device with pairing code, and leave that dialog open ", "1. Откройте «Параметры разработчика» → «Беспроводная отладка» → «Сопряжение устройства с кодом сопряжения» и оставьте этот диалог открытым ") +
                                    Str.s("(use split screen, a floating window, or the other display).\n2. Type the six-digit code here. The port fills in by itself.", "(используйте разделённый экран, плавающее окно или второй дисплей).\n2. Введите шестизначный код здесь. Порт заполнится автоматически."),
                                13.sp, C.dim, maxLines = 6,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Field(code, Str.s("Pairing code",  "Код сопряжения"), Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                                Field(port, Str.s("Port",  "Порт"), Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                                Pill(Str.s("Pair",  "Сопрячь"), accent = code.length == 6 && port.isNotEmpty()) {
                                    val p = port.toIntOrNull()
                                    if (code.length == 6 && p != null) Adb.pair(this@MainActivity, p, code)
                                }
                            }
                            Pill(Str.s("Open Developer options",  "Открыть параметры разработчика")) {
                                try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                            }
                        }
                    } else if (!helper) {
                        Pill(Str.s("Pair with Wireless debugging",  "Сопряжение через беспроводную отладку")) { showPair = true }
                    }
                    val incomplete = !canWrite || !flags || !(service && running) || !helper
                    if (incomplete && Prefs.paired && !Adb.working) {
                        Pill(Str.s("Finish setup",  "Завершить настройку"), accent = true) { Adb.provision(this@MainActivity) }
                    } else if (!canWrite && !Prefs.paired) {
                        Label(Str.s("HyperDesk has not been set up yet. The setup guide does it in three steps, without a computer.", "HyperDesk ещё не настроен. Руководство по настройке сделает это за три шага — без компьютера."), 13.sp, C.dim, maxLines = 3)
                        Pill(Str.s("Open setup guide",  "Открыть руководство"), accent = true) { showGuide = true }
                    }
                }

                Card(Str.s("Wallpaper",  "Обои")) {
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

                Card(Str.s("Display",  "Дисплей")) {
                    Label(Str.s("Interface size on the monitor",  "Размер интерфейса на мониторе"), 15.sp, C.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (v in listOf(85, 100, 115, 130, 150)) {
                            Pill("$v%", accent = scale == v) {
                                scale = v
                                Prefs.scale = v
                                DeskService.instance?.desk?.applyScale()
                            }
                        }
                    }
                    Label(Str.s("Larger sizes make text and controls bigger in every app on the monitor. Needs the window helper.",  "Крупный размер увеличивает текст и элементы управления во всех приложениях на мониторе. Нужен помощник окон."), 13.sp, C.dim, maxLines = 3)
                }

                Card(Str.s("Phone as touchpad",  "Телефон как тачпад")) {
                    Label(Str.s("Use the phone's screen as a touchpad and keyboard for the monitor when no mouse is attached.",  "Использовать экран телефона как тачпад и клавиатуру для монитора, когда мышь не подключена."), 13.sp, C.dim, maxLines = 3)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(Str.s("Open touchpad",  "Открыть тачпад"), accent = true) { TouchpadActivity.open(this@MainActivity) }
                    }
                    Toggle(Str.s("Open it automatically",  "Открывать автоматически"), Str.s("When a monitor is connected and no mouse is found.",  "Когда монитор подключён, а мышь не найдена."), autoTouchpad) {
                        autoTouchpad = it; Prefs.autoTouchpad = it
                    }
                    Toggle(Str.s("Keyboard on demand",  "Клавиатура по запросу"), Str.s("Off by default: picking a text field on the monitor brings up the phone's keyboard when no keyboard is attached.",  "По умолчанию выключено: при выборе текстового поля на мониторе появится клавиатура телефона, если внешняя клавиатура не подключена."), autoKeyboard) {
                        autoKeyboard = it; Prefs.autoKeyboard = it
                    }
                }

                Card(Str.s("Look",  "Оформление")) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val shape = RoundedCornerShape(12.dp)
                        Box(Modifier.width(150.dp).aspectRatio(2.4f).clip(shape).background(C.field).border(2.dp, if (wallpaper == -1) C.accent else C.stroke, shape)
                            .mouseClick { if (photoPreview != null && wallpaper != -1) { wallpaper = -1; Prefs.wallpaper = -1; DeskService.instance?.desk?.decor?.reloadWallpaper() } else pickPhoto.launch("image/*") },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (photoPreview != null) Image(photoPreview, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            else Label(Str.s("Your photo",  "Ваше фото"), 12.sp, C.dim)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(Str.s("Use your own picture as the wallpaper",  "Использовать свою картинку в качестве обоев"), 15.sp, C.text, maxLines = 2)
                            Pill(if (photoPreview != null) Str.s("Choose another photo",  "Выбрать другое фото") else Str.s("Choose a photo",  "Выбрать фото")) { pickPhoto.launch("image/*") }
                        }
                    }
                    Label(Str.s("Accent colour",  "Акцентный цвет"), 15.sp, C.text)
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
                    Toggle(Str.s("Taskbar on the left",  "Панель задач слева"), Str.s("Start button and apps at the left edge instead of the middle.",  "Кнопка «Пуск» и приложения у левого края, а не по центру."), taskbarLeft) {
                        taskbarLeft = it; Prefs.taskbarLeft = it
                        DeskService.instance?.desk?.taskbarLeft = it
                    }
                }

                Card(Str.s("Behaviour",  "Поведение")) {
                    Toggle(Str.s("Do not disturb while docked",  "Не беспокоить при подключении"), Str.s("Silences the phone while a monitor is connected and turns it back when you unplug.",  "Заглушает телефон, пока подключён монитор, и снимает заглушку при отключении."), dockDnd) {
                        dockDnd = it; Prefs.dockDnd = it
                        DeskService.instance?.desk?.applyDockDnd()
                    }
                    Toggle(Str.s("Show notifications on the monitor",  "Показывать уведомления на мониторе"), Str.s("A card in the top right corner when one arrives, and a list in quick settings.", "Карточка в правом верхнем углу при появлении уведомления и список в быстрых настройках."), notifications) {
                        notifications = it; Prefs.notifications = it
                    }
                    Toggle(Str.s("Keep the mouse on the monitor",  "Держать курсор на мониторе"), Str.s("Bind external mice and touchpads to the monitor while it is connected.",  "Привязывать внешние мыши и тачпады к монитору, пока он подключён."), autoMouse) {
                        autoMouse = it; Prefs.autoMouse = it
                        ShellClient.request("mouse", if (it) Sys.monitor(this@MainActivity)?.displayId ?: -1 else -1)
                    }
                    Toggle(Str.s("Turn the phone screen off when docked",  "Выключать экран телефона при подключении"), Str.s("The monitor stays on. Press the power button to bring the phone screen back.",  "Монитор продолжит работать. Чтобы вернуть экран телефона, нажмите кнопку питания."), panelOff) {
                        panelOff = it; Prefs.panelOff = it
                    }
                }

                Card(Str.s("Console mode", "Режим приставки")) {
                    Label(
                        Str.s("Big screen instead of desktop: app grid, categories, favorites and “Continue”. ", "Большой экран вместо рабочего стола: сетка приложений, категории, избранное и «Продолжить». ") +
                            Str.s("Gamepad control: A — launch, B — back, X — app switcher, Y — close, ", "Управление с геймпада: A — запуск, B — назад, X — переключатель приложений, Y — закрыть, ") +
                            Str.s("LB/RB — categories, Start — app settings, Guide — menu. ", "LB/RB — категории, Start — настройки приложения, Guide — меню. ") +
                            Str.s("The app launches in the mode selected for it (see below).", "Приложение запускается в выбранном для него режиме (см. ниже)."),
                        13.sp, C.dim, maxLines = 6,
                    )
                    Toggle(Str.s("Enable console mode", "Включить режим приставки"), Str.s("When a monitor is connected, the console launcher opens immediately. ", "При подключении монитора сразу открывается лаунчер приставки. ") +
                        Str.s("Switch to regular desktop — in the Guide menu or with the B button on the home screen.", "Выйти в обычный рабочий стол — в меню Guide или кнопкой B на главном экране."), bigMode) { on ->
                        bigMode = on
                        Prefs.bigscreen = on
                        DeskService.instance?.desk?.let { if (on) it.showBig() else it.exitBigMode() }
                    }
                    if (bigMode) {
                        @Suppress("UNUSED_VARIABLE") val ct = catTick
                        Label(Str.s("App category in console mode", "Категория приложения в режиме приставки"), 15.sp, C.text)
                        val catOptions = remember(catTick) {
                            listOf("" to Str.s("No category", "Без категории")) + (Big.base + Big.userCats()).filter { it.id != "all" && it.id != "fav" }.map { it.id to it.name }
                        }
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.field).padding(horizontal = 12.dp, vertical = 11.dp)) {
                            if (catQuery.isEmpty()) Label(Str.s("Search app", "Поиск приложения"), 14.sp, C.dim)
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
                            Label(if (Apps.all.isEmpty()) Str.s("Loading app list…", "Загружаем список приложений…") else Str.s("Nothing found", "Ничего не найдено"), 13.sp, C.dim)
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

                Card(Str.s("Per-app launch modes", "Режим запуска приложений")) {
                    Label(
                        Str.s("Choose how apps from the list open on the monitor. Full screen takes the whole monitor (taskbar and system navigation hidden); ", "Выбери, как приложения из списка открываются на мониторе. Полный экран забирает себе весь монитор (панель задач и системная навигация скрыты); ") +
                            Str.s("soft full screen — the same, but the phone's navigation is left alone (for games and finicky apps); ", "мягкий полный экран — так же, но навигация телефона не трогается (для игр и капризных приложений); ") +
                            Str.s("a maximized window fills the work area (taskbar visible).", "развёрнутое окно занимает рабочую область (панель задач видна)."),
                        13.sp, C.dim, maxLines = 5,
                    )
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.field).padding(horizontal = 12.dp, vertical = 11.dp)) {
                        if (fsQuery.isEmpty()) Label(Str.s("Search app", "Поиск приложения"), 14.sp, C.dim)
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
                        Label(if (Apps.all.isEmpty()) Str.s("Loading app list…", "Загружаем список приложений…") else Str.s("Nothing found", "Ничего не найдено"), 13.sp, C.dim)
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

                Card(Str.s("Keyboard shortcuts",  "Горячие клавиши")) {
                    Shortcut("Meta", Str.s("Open or close the start menu",  "Открыть или закрыть меню «Пуск»"))
                    Shortcut("Alt + Tab", Str.s("Switch between windows",  "Переключение между окнами"))
                    Shortcut("Meta + 1 … 9", Str.s("Open or switch to that taskbar app",  "Открыть или переключиться на приложение с панели задач"))
                    Shortcut("Meta + ← / →", Str.s("Snap the window to the left or right half",  "Прикрепить окно к левой или правой половине"))
                    Shortcut("Meta + ↑ / ↓", Str.s("Maximize or restore / minimize",  "Развернуть или восстановить / свернуть"))
                    Shortcut("Meta + F  or  F11", Str.s("Full screen for the current window",  "Полный экран для текущего окна"))
                    Shortcut("Meta + D", Str.s("Show the desktop",  "Показать рабочий стол"))
                    Shortcut("Meta + A", Str.s("Quick settings",  "Быстрые настройки"))
                    Shortcut("Meta + Shift + S", Str.s("Screenshot of the monitor",  "Снимок экрана монитора"))
                    Shortcut("Alt + F4", Str.s("Close the window",  "Закрыть окно"))
                }

                Card(Str.s("Mouse",  "Мышь")) {
                    Shortcut(Str.s("Drag title bar",  "Перетаскивание за заголовок"), Str.s("Move; drag to an edge or corner to snap, to the top to maximize", "Перемещение; к краю или углу — прикрепить, к верхнему краю — развернуть"))
                    Shortcut(Str.s("Double-click title",  "Двойной клик по заголовку"), Str.s("Maximize or restore",  "Развернуть или восстановить"))
                    Shortcut(Str.s("Drag edges",  "Перетаскивание за края"), Str.s("Resize",  "Изменить размер"))
                    Shortcut(Str.s("Right-click title",  "Правый клик по заголовку"), Str.s("Window menu with every snap layout",  "Меню окна со всеми вариантами прикрепления"))
                    Shortcut(Str.s("Right-click icon",  "Правый клик по значку"), Str.s("Window and pin options",  "Параметры окна и закрепления"))
                    Shortcut(Str.s("Middle-click icon",  "Клик колесом по значку"), Str.s("Close the app's windows",  "Закрыть все окна приложения"))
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
        var lang by remember { mutableStateOf(Prefs.lang) }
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
        val titles = listOf(Str.s("Welcome", "Знакомство"), Str.s("Wireless debugging", "Беспроводная отладка"), Str.s("Pairing", "Сопряжение"), Str.s("Finish", "Завершение"))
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
                    Label(Str.s("Step ${step + 1} of ${titles.size}",  "Шаг ${step + 1} из ${titles.size}"), 12.sp, C.dim, modifier = Modifier.weight(1f))
                    HoverBox(Modifier.height(30.dp), onClick = { finish() }) { Label(Str.s("Skip setup", "Пропустить настройку"), 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp)) }
                    Spacer(Modifier.width(8.dp))
                    Pill("RU", accent = lang == "ru") { Prefs.lang = "ru"; lang = "ru" }
                    Spacer(Modifier.width(6.dp))
                    Pill("EN", accent = lang == "en") { Prefs.lang = "en"; lang = "en" }
                }
                Spacer(Modifier.height(18.dp))

                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (step) {
                        0 -> {
                            GuideTitle(Str.s("Welcome to HyperDesk",  "Добро пожаловать в HyperDesk"), Str.s("Turns an external monitor into a desktop: windows you can move and resize, a taskbar, a start menu and keyboard shortcuts.", "Превращает внешний монитор в рабочий стол: перемещаемые и изменяемые окна, панель задач, меню «Пуск» и горячие клавиши."))
                            GuideCard {
                                Bullet(Str.s("A monitor connected to the phone's USB-C port, directly or through a dock.", "Монитор, подключённый к порту USB-C телефона — напрямую или через док-станцию."))
                                Bullet(Str.s("A mouse and keyboard are optional. Without them, the phone becomes the touchpad and keyboard.", "Мышь и клавиатура не обязательны: без них телефон станет тачпадом и клавиатурой."))
                                Bullet(Str.s("Wi-Fi, for setup and after each restart of the phone. No computer is needed.", "Wi-Fi — для настройки и после каждой перезагрузки телефона. Компьютер не нужен."))
                            }
                            Label(Str.s("Setup is three short steps, all on this phone: switch on Wireless debugging, type one code, and HyperDesk does the rest.", "Настройка состоит из трёх коротких шагов прямо на телефоне: включите беспроводную отладку, введите один код — остальное HyperDesk сделает сам."), 14.sp, C.dim, maxLines = 5)
                        }
                        1 -> {
                            GuideTitle(Str.s("Switch on Wireless debugging",  "Включите беспроводную отладку"), Str.s("HyperDesk sets itself up through the phone's own debugging connection. Nothing leaves the phone.",  "HyperDesk настраивается через собственное отладочное соединение телефона. Ничего не покидает телефон."))
                            GuideCard {
                                GuideStatus(devOptions, Str.s("Developer options are unlocked",  "Параметры разработчика разблокированы"), Str.s("Developer options are locked",  "Параметры разработчика заблокированы"))
                                if (!devOptions) {
                                    Label(Str.s("Open About phone and tap “OS version” seven times.",  "Откройте «О телефоне» и семь раз нажмите «Версия ОС»."), 13.sp, C.dim, maxLines = 3)
                                    Pill(Str.s("Open About phone",  "Открыть «О телефоне»"), accent = true) { Sys.open(this@MainActivity, Settings.ACTION_DEVICE_INFO_SETTINGS) }
                                }
                                GuideStatus(wifi, Str.s("Wi-Fi is connected",  "Wi-Fi подключён"), Str.s("Wi-Fi is not connected",  "Wi-Fi не подключён"))
                                if (!wifi) Pill(Str.s("Open Wi-Fi settings",  "Открыть настройки Wi-Fi")) { Sys.open(this@MainActivity, Settings.ACTION_WIFI_SETTINGS) }
                                GuideStatus(wireless, Str.s("Wireless debugging is on",  "Беспроводная отладка включена"), Str.s("Wireless debugging is off",  "Беспроводная отладка выключена"))
                                if (!wireless && devOptions) {
                                    Label(Str.s("In Developer options, turn on “Wireless debugging” and allow it for this network.", "В параметрах разработчика включите «Беспроводная отладка» и разрешите её для этой сети."), 13.sp, C.dim, maxLines = 3)
                                    Pill(Str.s("Open Developer options",  "Открыть параметры разработчика"), accent = true) { Sys.open(this@MainActivity, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
                                }
                            }
                            if (paired) Label(Str.s("Already paired, so HyperDesk can switch Wireless debugging on by itself from now on.", "Уже сопряжено — теперь HyperDesk сможет сам включать беспроводную отладку."), 13.sp, C.dim, maxLines = 3)
                        }
                        2 -> {
                            GuideTitle(Str.s("Pair HyperDesk with this phone",  "Сопрягите HyperDesk с этим телефоном"), Str.s("One six-digit code, typed once. You will not need to do this again.", "Один шестизначный код, вводится один раз. Больше это не понадобится."))
                            GuideStatus(paired, Str.s("Paired",  "Сопряжено"), if (Adb.working) Str.s("Pairing…",  "Сопряжение…") else Str.s("Not paired yet",  "Ещё не сопряжено"))
                            if (!paired) {
                                GuideCard {
                                    Bullet(Str.s("Tap the button below. Developer options opens and a HyperDesk notification appears.",  "Нажмите кнопку ниже: откроются параметры разработчика и появится уведомление HyperDesk."))
                                    Bullet(Str.s("Open Wireless debugging → “Pair device with pairing code”.",  "Откройте «Беспроводная отладка» → «Сопряжение устройства с кодом сопряжения»."))
                                    Bullet(Str.s("Pull down the notifications and type the code into the HyperDesk one. Leave the pairing dialog open while you do.",  "Разверните шторку уведомлений и введите код в уведомлении HyperDesk. Диалог сопряжения оставьте открытым."))
                                    Pill(Str.s("Start pairing",  "Начать сопряжение"), accent = true) { startPairing() }
                                }
                                if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                                HoverBox(Modifier.height(34.dp), onClick = { manual = !manual }) {
                                    Label(if (manual) Str.s("Hide",  "Скрыть") else Str.s("Type the code here instead",  "Иначе введите код здесь"), 13.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                                }
                                if (manual) GuideCard {
                                    Label(Str.s("Keep the pairing dialog visible in split screen or a floating window. The port fills in by itself.",  "Держите диалог сопряжения видимым — в режиме разделённого экрана или плавающим окном. Порт заполнится автоматически."), 13.sp, C.dim, maxLines = 3)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Field(code, Str.s("Pairing code",  "Код сопряжения"), Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                                        Field(port, Str.s("Port",  "Порт"), Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                                        Pill(Str.s("Pair",  "Сопрячь"), accent = code.length == 6 && port.isNotEmpty()) {
                                            val p = port.toIntOrNull()
                                            if (code.length == 6 && p != null) Adb.pair(this@MainActivity, p, code)
                                        }
                                    }
                                }
                                HoverBox(Modifier.height(34.dp), onClick = { computer = !computer }) {
                                    Label(if (computer) Str.s("Hide",  "Скрыть") else Str.s("Use a computer instead",  "Использовать компьютер"), 13.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                                }
                                if (computer) GuideCard {
                                    Label(Str.s("With the phone connected to a computer that has adb, run this once. HyperDesk can then switch on desktop mode and its taskbar itself; the helper is started with scripts/start-helper.sh from the HyperDesk repository.", "Подключив телефон к компьютеру с adb, один раз выполните эту команду. После этого HyperDesk сам включит режим рабочего стола и панель задач; помощник запускается скриптом scripts/start-helper.sh из репозитория HyperDesk."), 13.sp, C.dim, maxLines = 3)
                                    Code("adb shell pm grant dev.hyperdesk android.permission.WRITE_SECURE_SETTINGS")
                                }
                            }
                        }
                        else -> {
                            // Run the automatic part once on arriving here, if there is anything left to do.
                            LaunchedEffect(Unit) { if (!all && paired && !Adb.working) Adb.provision(this@MainActivity) }
                            GuideTitle(
                                if (all) Str.s("You're set",  "Всё готово") else if (Adb.working) Str.s("Finishing up",  "Завершаем") else Str.s("Almost there",  "Почти готово"),
                                if (all) Str.s("Connect a monitor and the desktop appears on it.",  "Подключите монитор — и на нём появится рабочий стол.")
                                else if (Adb.working) Str.s("HyperDesk is setting itself up. This takes a few seconds.",  "HyperDesk настраивается. Это займёт несколько секунд.")
                                else Str.s("Something is not finished yet. Try again, or go back a step.", "Что-то ещё не завершено. Попробуйте снова или вернитесь на шаг назад."),
                            )
                            GuideCard {
                                val live = Adb.steps
                                if (live.isNotEmpty() && !all) {
                                    live.forEach { st -> GuideStatus(st.state == 2, st.label, st.label + if (st.state == 1) " …" else if (st.state == 3) Str.s("— failed",  " — ошибка") else "") }
                                } else {
                                    GuideStatus(canWrite, Str.s("Permission to change settings",  "Разрешение на изменение настроек"), Str.s("Permission to change settings — missing",  "Разрешение на изменение настроек — отсутствует"))
                                    GuideStatus(flags, Str.s("Desktop mode",  "Режим рабочего стола"), Str.s("Desktop mode — off",  "Режим рабочего стола — выключен"))
                                    GuideStatus(service, Str.s("Taskbar service",  "Служба панели задач"), Str.s("Taskbar service — not running",  "Служба панели задач — не запущена"))
                                    GuideStatus(helper, Str.s("Window helper",  "Помощник окон"), Str.s("Window helper — not running",  "Помощник окон — не запущен"))
                                }
                                GuideStatus(monitor, Str.s("Monitor connected",  "Монитор подключён"), Str.s("No monitor connected yet",  "Монитор ещё не подключён"))
                            }
                            if (!all && !Adb.working) {
                                if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 5)
                                if (Adb.needsSecurityToggle) GuideCard {
                                    Label(Str.s("One more switch on Xiaomi phones",  "Ещё один переключатель на телефонах Xiaomi"), 14.sp, C.text, FontWeight.Medium)
                                    Bullet(Str.s("In Developer options, turn on “USB debugging (Security settings)”. The phone asks you to sign in to a Mi account and confirm three warnings.", "В параметрах разработчика включите «Отладка по USB (настройки безопасности)». Телефон попросит войти в аккаунт Mi и подтвердить три предупреждения."))
                                    Pill(Str.s("Open Developer options",  "Открыть параметры разработчика")) { Sys.open(this@MainActivity, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
                                }
                                Pill(if (paired) Str.s("Try again",  "Повторить") else Str.s("Go back and pair",  "Вернуться и выполнить сопряжение"), accent = true) {
                                    if (paired) Adb.provision(this@MainActivity) else step = 2
                                }
                            }
                            if (all) {
                                GuideCard {
                                    Label(Str.s("Keep it running",  "Чтобы не закрывалось"), 14.sp, C.text, FontWeight.Medium)
                                    Bullet(Str.s("HyperOS closes apps it thinks are idle. Lock HyperDesk in the recent-apps screen, and set its battery use to “No restrictions”.", "HyperOS закрывает приложения, которые считает неактивными. Закрепите HyperDesk в списке недавних приложений и установите для него расход батареи «Без ограничений»."))
                                    Pill(Str.s("Open HyperDesk's app settings",  "Открыть настройки приложения HyperDesk")) {
                                        try {
                                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        } catch (_: Exception) {}
                                    }
                                }
                                GuideCard {
                                    Label(Str.s("Good to know",  "Полезно знать"), 14.sp, C.text, FontWeight.Medium)
                                    Bullet(Str.s("Meta opens the start menu, Alt+Tab switches windows, Meta+F is full screen.", "Meta открывает меню «Пуск», Alt+Tab переключает окна, Meta+F — полный экран."))
                                    Bullet(Str.s("Drag a title bar to an edge to snap; right-click it for every layout.",  "Перетащите заголовок к краю, чтобы прикрепить окно; правый клик — все варианты разметки."))
                                    Bullet(Str.s("No mouse? The phone turns into a touchpad when the monitor connects.",  "Нет мыши? Телефон превратится в тачпад при подключении монитора."))
                                    Bullet(Str.s("After restarting the phone, HyperDesk needs Wi-Fi once to start its helper again.", "После перезагрузки телефона понадобится Wi-Fi один раз — чтобы снова запустить помощник."))
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (step > 0) Pill(Str.s("Back",  "Назад")) { step-- }
                    Spacer(Modifier.weight(1f))
                    val last = step == titles.size - 1
                    Pill(if (last) Str.s("Finish",  "Готово") else if (done[step]) Str.s("Next",  "Далее") else Str.s("Skip this step",  "Пропустить шаг"), accent = last || done[step]) {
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
                "" to Str.s("Normal window", "Обычное окно"),
                "max" to Str.s("Maximized", "Развёрнутое"),
                "fs" to Str.s("Full screen",  "Полный экран"),
                "soft" to Str.s("Soft full screen", "Мягкий полный экран"),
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
