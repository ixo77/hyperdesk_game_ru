package dev.hyperdesk

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Режим приставки: категории и служебные списки, разделяемые UI и логикой. */
object Big {
    data class Cat(val id: String, val name: String)

    val base = listOf(
        Cat("all", Str.s("All", "Все")),
        Cat("fav", Str.s("♥ Favorites", "♥ Избранное")),
        Cat("games", Str.s("Games", "Игры")),
        Cat("emu", Str.s("Emulators", "Эмуляторы")),
        Cat("pc", Str.s("PC games", "ПК-игры")),
        Cat("media", Str.s("Media", "Медиа")),
        Cat("service", Str.s("Services", "Сервисы")),
    )

    fun userCats(): List<Cat> = Prefs.bigCats.split(',').filter { it.contains(':') }.mapNotNull {
        val id = it.substringBefore(':').trim()
        val n = it.substringAfter(':').trim()
        if (id.isEmpty() || n.isEmpty()) null else Cat(id, n)
    }

    fun cats(): List<Cat> = base + userCats()

    fun add(name: String) {
        val clean = name.replace(',', ' ').replace(':', ' ').trim()
        if (clean.isEmpty()) return
        val id = "c" + System.currentTimeMillis()
        val cur = Prefs.bigCats
        Prefs.bigCats = if (cur.isEmpty()) "$id:$clean" else "$cur,$id:$clean"
    }

    fun count(id: String): Int = when (id) {
        "all" -> Apps.all.size
        "fav" -> Apps.all.count { Prefs.favorite(it.pkg) }
        else -> Apps.all.count { Prefs.category(it.pkg) == id }
    }

    fun modeName(mode: String) = when (mode) {
        "max" -> Str.s("Maximized", "Развёрнутое")
        "fs" -> Str.s("Full screen",  "Полный экран")
        "soft" -> Str.s("Soft full", "Мягкий полный")
        else -> Str.s("Normal window", "Обычное окно")
    }

    val launchCodes = listOf("", "max", "fs", "soft")
}

class BigCell(val app: AppEntry, val hero: Boolean = false)

private object BC {
    val bg = Color(0xFF0A0E18)
    val panel = Color(0xFF111827)
    val card = Color(0xFF101625)
    val stroke = Color(0xFF222C44)
    val text = Color(0xFFE8ECF5)
    val dim = Color(0xFF8B93A7)
    val accent = Color(0xFF3B82F6)
    val accent2 = Color(0xFF6D9CFF)
    val ok = Color(0xFF34D399)
    val danger = Color(0xFFF87171)
}

private class Metrics(val k: Float) {
    fun d(v: Number) = (v.toFloat() * k).dp
    fun s(v: Number) = (v.toFloat() * k).sp
}

private fun tileBrush(pkg: String): Brush {
    val palettes = listOf(
        Color(0xFF1B4332) to Color(0xFF07130D),
        Color(0xFF3B2A6B) to Color(0xFF0D0A1A),
        Color(0xFF123B5C) to Color(0xFF07121C),
        Color(0xFF5A2E1F) to Color(0xFF160D09),
        Color(0xFF2B3A4A) to Color(0xFF0A1016),
        Color(0xFF4A2340) to Color(0xFF140A12),
    )
    val (a, b) = palettes[(pkg.hashCode() and 0x7fffffff) % palettes.size]
    return Brush.linearGradient(listOf(a, b))
}

// ---------------------------------------------------------------- screen

@Composable
fun BigScreenContent(desk: Desk) {
    val den = LocalDensity.current.density
    val raw = (desk.screen.width().toFloat() / den) / 1280f
    val m = remember(raw) { Metrics(if (raw > 0.15f) raw else 1f) }
    val tick = desk.bigTick
    Box(Modifier.fillMaxSize().background(BC.bg)) {
        when (desk.bigOverlay) {
            "settings" -> BigSettingsPage(desk, m)
            "appsettings" -> BigAppSettings(desk, m)
            "switcher" -> BigSwitcher(desk, m)
            "guide" -> BigGuide(desk, m)
            else -> BigHome(desk, m)
        }
    }
}

@Composable
private fun BigHome(desk: Desk, m: Metrics) {
    Column(Modifier.fillMaxSize()) {
        BigHeader(desk, m)
        Row(Modifier.fillMaxSize()) {
            BigRail(desk, m)
            BigGrid(desk, m, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun BigHeader(desk: Desk, m: Metrics) {
    Row(
        Modifier.fillMaxWidth().height(m.d(58)).background(Color(0xE60A0E18)).padding(horizontal = m.d(22)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.d(14)),
    ) {
        Row {
            Label("HYPER", m.s(21), Color.White, FontWeight.ExtraBold)
            Label("DESK", m.s(21), BC.accent2, FontWeight.ExtraBold)
        }
        Row(
            Modifier.clip(RoundedCornerShape(m.d(999))).background(Color(0xFF0E1322))
                .border(m.d(1), BC.stroke, RoundedCornerShape(m.d(999))).padding(m.d(4)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderChip(desk, "🎮 BigScreen", true, m) { }
            HeaderChip(desk, "🖥 Desktop", false, m) { desk.exitBigMode() }
        }
        Spacer(Modifier.weight(1f))
        HeaderChip(desk, Str.s("⚙ App settings", "⚙ Настройки приложений"), false, m) { desk.openSettingsOverlay() }
        Row(
            Modifier.clip(RoundedCornerShape(m.d(999))).background(Color(0xFF0E1322))
                .border(m.d(1), BC.stroke, RoundedCornerShape(m.d(999))).padding(horizontal = m.d(12), vertical = m.d(7)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(m.d(8)).clip(RoundedCornerShape(m.d(4))).background(BC.ok))
            Spacer(Modifier.width(m.d(8)))
            Label("GameSir Nova Lite 2", m.s(12), Color(0xFF9AA5BD))
        }
        BigClock(m)
    }
}

@Composable
private fun HeaderChip(desk: Desk, text: String, accent: Boolean, m: Metrics, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(m.d(999)))
            .background(if (accent) BC.accent else Color.Transparent)
            .mouseClick(onClick = onClick)
            .padding(horizontal = m.d(16), vertical = m.d(8)),
    ) { Label(text, m.s(13), if (accent) Color.White else BC.dim, if (accent) FontWeight.SemiBold else FontWeight.Normal) }
}

@Composable
private fun BigClock(m: Metrics) {
    var t by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            delay(15000)
        }
    }
    Label(t, m.s(14), Color(0xFFC3CBE0))
}

@Composable
private fun BigRail(desk: Desk, m: Metrics) {
    val cats = Big.cats()
    Column(Modifier.width(m.d(190)).fillMaxHeight().padding(start = m.d(14), top = m.d(10), end = m.d(6))) {
        cats.forEachIndexed { i, c ->
            val on = desk.bigCat == c.id
            val foc = desk.bigZone == "rail" && desk.bigRailIdx == i
            val shape = RoundedCornerShape(m.d(10))
            Row(
                Modifier.fillMaxWidth().padding(vertical = m.d(2)).clip(shape)
                    .background(if (on) Color(0x333B82F6) else if (foc) Color(0xFF141D33) else Color.Transparent)
                    .border(m.d(1), if (foc) BC.accent2 else if (on) Color(0x553B82F6) else Color.Transparent, shape)
                    .mouseClick { desk.bigRailTap(i) }
                    .padding(horizontal = m.d(12), vertical = m.d(9)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label(c.name, m.s(14), if (on) Color.White else BC.dim, if (on) FontWeight.Medium else FontWeight.Normal, modifier = Modifier.weight(1f))
                Label(Big.count(c.id).toString(), m.s(11), BC.dim)
            }
        }
        val addFoc = desk.bigZone == "rail" && desk.bigRailIdx == cats.size
        Row(
            Modifier.fillMaxWidth().padding(top = m.d(8)).clip(RoundedCornerShape(m.d(10)))
                .border(m.d(1), if (addFoc) BC.accent2 else BC.stroke, RoundedCornerShape(m.d(10)))
                .mouseClick { desk.openAddCat() }
                .padding(vertical = m.d(9)),
            horizontalArrangement = Arrangement.Center,
        ) { Label(Str.s("＋ New category", "＋ Новая категория"), m.s(12), BC.dim) }
    }
}

@Composable
private fun BigGrid(desk: Desk, m: Metrics, modifier: Modifier) {
    val rows = remember(desk.bigCat, Apps.all, desk.bigTick) { desk.bigRows() }
    Box(modifier.padding(start = m.d(2), end = m.d(22), top = m.d(10), bottom = m.d(12))) {
        if (rows.isEmpty()) {
            Box(
                Modifier.fillMaxSize().border(m.d(1), BC.stroke, RoundedCornerShape(m.d(12))),
                contentAlignment = Alignment.Center,
            ) {
                Label(
                    Str.s("This category is empty. Create your own category or assign apps in settings (Start).", "В этой категории пока пусто. Создай свою категорию или назначь приложения в настройках (Start)."),
                    m.s(14), BC.dim, align = TextAlign.Center, maxLines = 3,
                )
            }
            return@Box
        }
        val grid = rememberLazyGridState()
        val hero = rows.firstOrNull()?.let { if (it.size == 1 && it[0].hero) it[0].app else null }
        val tiles = remember(desk.bigCat, Apps.all, desk.bigTick) { rows.flatMap { r -> r.filter { !it.hero }.map { it.app } } }

        // Keep the focused tile on screen. Animate only for small moves; jump when the list is long,
        // so holding the d-pad does not pile up scroll animations.
        LaunchedEffect(desk.bigRow, desk.bigCol, desk.bigCat, desk.bigZone) {
            if (desk.bigZone != "grid") return@LaunchedEffect
            val r = desk.bigRow - (if (hero != null) 1 else 0)
            if (r < 0) { grid.animateScrollToItem(0); return@LaunchedEffect }
            val idx = r * 5 + desk.bigCol
            if (idx >= tiles.size) return@LaunchedEffect
            grid.animateScrollToItem(idx.coerceAtLeast(0), scrollOffset = 0)
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(m.d(13)),
            verticalArrangement = Arrangement.spacedBy(m.d(13)),
        ) {
            if (hero != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "hero:" + hero.pkg) {
                    BigHero(desk, hero, m, desk.bigZone == "grid" && desk.bigRow == 0)
                }
            }
            itemsIndexed(tiles, key = { _, a -> a.pkg }) { i, app ->
                val ri = i / 5 + (if (hero != null) 1 else 0)
                val ci = i % 5
                BigTile(desk, app, m, Modifier.fillMaxWidth(), desk.bigZone == "grid" && desk.bigRow == ri && desk.bigCol == ci)
            }
        }
    }
}

@Composable
private fun BigTile(desk: Desk, app: AppEntry, m: Metrics, modifier: Modifier, sel: Boolean) {
    val shape = RoundedCornerShape(m.d(12))
    val running = desk.tasks.any { it.pkg == app.pkg }
    Box(
        modifier.aspectRatio(4f / 3f).clip(shape)
            .background(tileBrush(app.pkg))
            .border(if (sel) m.d(3) else m.d(1), if (sel) BC.accent2 else BC.stroke, shape)
            .mouseClick { desk.bigLaunch(app.pkg) },
    ) {
        Image(app.icon, null, Modifier.align(Alignment.Center).size(m.d(54)))
        Box(
            Modifier.fillMaxWidth().fillMaxHeight(0.55f).align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF20A0E18)))),
        )
        Label(
            app.label, m.s(13), Color.White, FontWeight.SemiBold,
            Modifier.align(Alignment.BottomStart).padding(horizontal = m.d(10), vertical = m.d(9)),
        )
        Box(
            Modifier.align(Alignment.TopStart).padding(m.d(7)).clip(RoundedCornerShape(m.d(6)))
                .background(Color(0xCC0A0E18)).border(m.d(1), BC.stroke, RoundedCornerShape(m.d(6)))
                .padding(horizontal = m.d(7), vertical = m.d(3)),
        ) { Label(Big.modeName(Prefs.launchMode(app.pkg)), m.s(10), Color(0xFFC9D2E6)) }
        if (running) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(m.d(7)).clip(RoundedCornerShape(m.d(6)))
                    .background(Color(0xCC0A0E18)).padding(horizontal = m.d(6), vertical = m.d(3)),
            ) { Label(Str.s("● running", "● запущено"), m.s(10), BC.ok) }
        }
    }
}

@Composable
private fun BigHero(desk: Desk, app: AppEntry, m: Metrics, sel: Boolean) {
    val shape = RoundedCornerShape(m.d(14))
    Row(
        Modifier.fillMaxWidth().height(m.d(112)).clip(shape).background(tileBrush(app.pkg))
            .border(if (sel) m.d(3) else m.d(1), if (sel) BC.accent2 else BC.stroke, shape)
            .mouseClick { desk.bigLaunch(app.pkg) }.padding(horizontal = m.d(22)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(app.icon, null, Modifier.size(m.d(64)))
        Spacer(Modifier.width(m.d(16)))
        Column {
            Label(Str.s("CONTINUE", "ПРОДОЛЖИТЬ"), m.s(11), BC.accent2, FontWeight.Bold)
            Label(app.label, m.s(24), Color.White, FontWeight.Bold)
            Label(Str.s("${Big.modeName(Prefs.launchMode(app.pkg))} · gamepad ✓", "${Big.modeName(Prefs.launchMode(app.pkg))} · геймпад ✓"), m.s(12), BC.dim)
        }
        Spacer(Modifier.weight(1f))
        Box(
            Modifier.clip(RoundedCornerShape(m.d(10))).background(BC.accent)
                .padding(horizontal = m.d(20), vertical = m.d(11)),
        ) { Label(Str.s("▶ Play (A)", "▶ Играть (A)"), m.s(14), Color.White, FontWeight.SemiBold) }
    }
}

// ---------------------------------------------------------------- settings list

@Composable
private fun BigSettingsPage(desk: Desk, m: Metrics) {
    val apps = Apps.all
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(m.d(58)).padding(horizontal = m.d(22)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.d(14)),
        ) {
            Box(
                Modifier.clip(RoundedCornerShape(m.d(10))).background(Color(0xFF131A2C))
                    .border(m.d(1), BC.stroke, RoundedCornerShape(m.d(10)))
                    .mouseClick { desk.bigCloseOverlay() }.padding(horizontal = m.d(14), vertical = m.d(8)),
            ) { Label(Str.s("← Back", "← Назад"), m.s(13), BC.text) }
            Column {
                Label(Str.s("App settings", "Настройки приложений"), m.s(20), Color.White, FontWeight.Bold)
                Label(Str.s("${apps.size} apps · A — edit · B — back", "${apps.size} приложений · A — изменить · B — назад"), m.s(11), BC.dim)
            }
        }
        val listState = rememberLazyListState()
        LaunchedEffect(desk.bigSetRow) {
            listState.animateScrollToItem(desk.bigSetRow.coerceIn(0, (apps.size - 1).coerceAtLeast(0)))
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = m.d(22)),
            verticalArrangement = Arrangement.spacedBy(m.d(6)),
        ) {
            itemsIndexed(apps, key = { _, a -> a.pkg }) { i, a ->
                val foc = i == desk.bigSetRow
                val shape = RoundedCornerShape(m.d(10))
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(if (foc) Color(0xFF16203A) else Color(0xFF111827))
                        .border(m.d(1), if (foc) BC.accent2 else Color(0xFF1E2740), shape)
                        .mouseClick { desk.bigOpenAppSettings(a.pkg) }.padding(horizontal = m.d(12), vertical = m.d(8)),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.d(12)),
                ) {
                    Image(a.icon, null, Modifier.size(m.d(30)))
                    Label(a.label, m.s(14), BC.text, modifier = Modifier.weight(1f), maxLines = 1)
                    Chip(Big.modeName(Prefs.launchMode(a.pkg)), BC.accent2, m)
                    Chip(Big.cats().firstOrNull { it.id == Prefs.category(a.pkg) }?.name ?: Str.s("No category", "Без категории"), BC.dim, m)
                    Chip(if (Prefs.favorite(a.pkg)) Str.s("♥ favorited", "♥ в избранном") else Str.s("♡ favorite", "♡ избранное"), if (Prefs.favorite(a.pkg)) Color(0xFFFF8FA3) else BC.dim, m)
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, color: Color, m: Metrics) {
    Box(
        Modifier.clip(RoundedCornerShape(m.d(6))).background(Color(0xFF0E1424))
            .border(m.d(1), BC.stroke, RoundedCornerShape(m.d(6)))
            .padding(horizontal = m.d(9), vertical = m.d(4)),
    ) { Label(text, m.s(11), color) }
}

// ---------------------------------------------------------------- per-app settings

@Composable
private fun BigAppSettings(desk: Desk, m: Metrics) {
    val app = Apps.all.firstOrNull { it.pkg == desk.bigSettingsFor } ?: return
    val mode = Prefs.launchMode(app.pkg)
    val cat = Big.cats().firstOrNull { it.id == Prefs.category(app.pkg) }?.name ?: Str.s("No category", "Без категории")
    Box(Modifier.fillMaxSize().background(Color(0xCC05070C)), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(m.d(18))
        Column(
            Modifier.width(m.d(620)).clip(shape).background(BC.panel).border(m.d(1), BC.stroke, shape).padding(m.d(24)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(app.icon, null, Modifier.size(m.d(44)))
                Spacer(Modifier.width(m.d(14)))
                Column {
                    Label(Str.s("Settings: ${app.label}", "Настройки: ${app.label}"), m.s(19), Color.White, FontWeight.Bold)
                    Label(Str.s("Stored per-package: launch mode — lm:<pkg>, category — cat:<pkg>", "Хранится per-package: режим запуска — lm:<pkg>, категория — cat:<pkg>"), m.s(11), BC.dim)
                }
            }
            Spacer(Modifier.height(m.d(16)))
            SettingRow(desk, 0, Str.s("Launch mode", "Режим запуска"), "‹  $mode  ›", m)
            SettingRow(desk, 1, Str.s("Category", "Категория"), "‹  $cat  ›", m)
            SettingRow(desk, 2, Str.s("Favorites", "Избранное"), if (Prefs.favorite(app.pkg)) Str.s("♥ yes", "♥ да") else Str.s("♡ no", "♡ нет"), m)
            Spacer(Modifier.height(m.d(14)))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.d(8)), verticalAlignment = Alignment.CenterVertically) {
                Label(Str.s("← → edit · A switch · B back", "← → изменить · A переключить · B назад"), m.s(11), BC.dim, modifier = Modifier.weight(1f))
                Pill(Str.s("Finish",  "Готово")) { desk.bigCloseOverlay() }
            }
        }
    }
}

@Composable
private fun SettingRow(desk: Desk, idx: Int, title: String, value: String, m: Metrics) {
    val foc = desk.bigSettingsRow == idx
    val shape = RoundedCornerShape(m.d(10))
    Row(
        Modifier.fillMaxWidth().padding(vertical = m.d(3)).clip(shape)
            .background(if (foc) Color(0xFF1B2338) else Color.Transparent)
            .border(m.d(1), if (foc) BC.accent2 else Color.Transparent, shape)
            .mouseClick { desk.bigSettingsRow = idx; desk.bigChangeSetting(idx, 1) }
            .padding(horizontal = m.d(12), vertical = m.d(11)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(title, m.s(14), BC.dim, modifier = Modifier.weight(1f))
        Label(value, m.s(14), if (foc) Color.White else BC.text, FontWeight.Medium)
    }
}

// ---------------------------------------------------------------- switcher

@Composable
private fun BigSwitcher(desk: Desk, m: Metrics) {
    val list = desk.bigSwitcherTasks()
    Box(Modifier.fillMaxSize().background(Color(0xCC05070C)), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(m.d(18))
        Column(
            Modifier.width(m.d(700)).clip(shape).background(BC.panel).border(m.d(1), BC.stroke, shape).padding(m.d(22)),
        ) {
            Label(Str.s("App switcher", "Переключатель приложений"), m.s(19), Color.White, FontWeight.Bold)
            Label(Str.s("← → select · A switch · Y close · B back", "← → выбор · A переключиться · Y закрыть · B назад"), m.s(11), BC.dim)
            Spacer(Modifier.height(m.d(14)))
            if (list.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(m.d(120)), contentAlignment = Alignment.Center) {
                    Label(Str.s("No running apps", "Нет запущенных приложений"), m.s(14), BC.dim)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.d(12))) {
                    list.forEachIndexed { i, t ->
                        val app = Apps.get(desk.ctx, t.pkg)
                        val sel = i == desk.bigSwIdx
                        val cell = RoundedCornerShape(m.d(12))
                        Column(
                            Modifier.weight(1f).clip(cell).background(if (sel) Color(0xFF1B2338) else Color(0xFF131A2C))
                                .border(m.d(2), if (sel) BC.accent2 else BC.stroke, cell)
                                .mouseClick { desk.bigSwIdx = i; desk.bigConfirm() }.padding(m.d(10)),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (app != null) Image(app.icon, null, Modifier.size(m.d(46)))
                            Spacer(Modifier.height(m.d(8)))
                            Label(app?.label ?: t.pkg, m.s(12), if (sel) Color.White else BC.dim, maxLines = 1, align = TextAlign.Center)
                        }
                    }
                }
            }
            Spacer(Modifier.height(m.d(14)))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Pill(Str.s("Back",  "Назад")) { desk.bigCloseOverlay() }
            }
        }
    }
}

// ---------------------------------------------------------------- guide

@Composable
private fun BigGuide(desk: Desk, m: Metrics) {
    val items = desk.bigGuide()
    Box(Modifier.fillMaxSize().background(Color(0xCC05070C)), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(m.d(18))
        Column(
            Modifier.width(m.d(430)).clip(shape).background(BC.panel).border(m.d(1), BC.stroke, shape).padding(m.d(20)),
        ) {
            Label(Str.s("Menu (Guide)", "Меню (Guide)"), m.s(19), Color.White, FontWeight.Bold)
            Label(Str.s("the central Home/Guide button on the gamepad", "центральная кнопка Home/Guide на геймпаде"), m.s(11), BC.dim)
            Spacer(Modifier.height(m.d(12)))
            items.forEachIndexed { i, it ->
                val foc = i == desk.bigGuideIdx
                val rs = RoundedCornerShape(m.d(9))
                Row(
                    Modifier.fillMaxWidth().padding(vertical = m.d(2)).clip(rs).background(if (foc) Color(0xFF1B2338) else Color.Transparent)
                        .mouseClick { desk.bigGuideIdx = i; desk.bigConfirm() }.padding(horizontal = m.d(12), vertical = m.d(11)),
                    verticalAlignment = Alignment.CenterVertically,
                ) { Label(it.first, m.s(14), if (foc) Color.White else BC.text, if (foc) FontWeight.Medium else FontWeight.Normal) }
            }
        }
    }
}

// ---------------------------------------------------------------- input window (add category)

@Composable
fun BigAddCat(desk: Desk) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.padding(1.dp).clip(shape).background(BC.panel).border(1.dp, BC.stroke, shape).padding(22.dp)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Enter, Key.NumPadEnter -> { desk.bigAddCatCommit(); true }
                    Key.Escape -> { desk.closeAddCat(); true }
                    else -> false
                }
            },
    ) {
        Label(Str.s("New category", "Новая категория"), 18.sp, Color.White, FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Label(Str.s("E.g.: “Roguelike”, “Family”, “Evening”", "Например: «Roguelike», «Семейные», «На вечер»"), 12.sp, BC.dim)
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF0B101D))
                .border(1.dp, BC.stroke, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (desk.bigAddText.isEmpty()) Label(Str.s("Category name", "Название категории"), 15.sp, BC.dim)
            BasicTextField(
                desk.bigAddText, { desk.bigAddText = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = SolidColor(BC.accent),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Pill(Str.s("Cancel", "Отмена")) { desk.closeAddCat() }
            Spacer(Modifier.width(8.dp))
            Pill(Str.s("Add", "Добавить"), accent = true) { desk.bigAddCatCommit() }
        }
    }
}
