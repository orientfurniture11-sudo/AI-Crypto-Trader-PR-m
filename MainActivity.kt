package com.aicryptotrader.pro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private val Bg = Color(0xFF08111F)
private val Panel = Color(0xFF111E30)
private val Accent = Color(0xFF39D6B4)
private val Muted = Color(0xFF91A3B8)
private val Red = Color(0xFFFF667A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TraderApp() }
    }
}

data class CoinSignal(
    val symbol: String,
    val price: Double,
    val change24h: Double,
    val signal: String,
    val quality: Int,
    val rsi: Double,
    val ema9: Double,
    val ema21: Double,
    val ema99: Double,
    val note: String
)

class MarketRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private fun get(url: String): String {
        val request = Request.Builder().url(url)
            .header("User-Agent", "AI-Crypto-Trader-PRO/1.0").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.string() ?: error("Empty response")
        }
    }

    suspend fun loadTopSignals(): List<CoinSignal> = withContext(Dispatchers.IO) {
        val tickerJson = JSONArray(get("https://fapi.binance.com/fapi/v1/ticker/24hr"))
        val candidates = mutableListOf<Triple<String, Double, Double>>()
        val excluded = listOf("USDCUSDT", "FDUSDUSDT", "TUSDUSDT", "USDPUSDT", "DAIUSDT",
            "BUSDUSDT", "USDEUSDT", "EURUSDT")
        for (i in 0 until tickerJson.length()) {
            val item = tickerJson.getJSONObject(i)
            val symbol = item.getString("symbol")
            if (!symbol.endsWith("USDT") || symbol in excluded) continue
            if (listOf("UPUSDT", "DOWNUSDT", "BULLUSDT", "BEARUSDT").any { symbol.endsWith(it) }) continue
            val quoteVolume = item.optDouble("quoteVolume", 0.0)
            if (quoteVolume <= 0) continue
            candidates.add(Triple(symbol, quoteVolume, item.optDouble("priceChangePercent", 0.0)))
        }
        val top = candidates.sortedByDescending { it.second }.take(20)
        top.mapNotNull { (symbol, _, change) ->
            runCatching {
                val candles = JSONArray(get("https://fapi.binance.com/fapi/v1/klines?symbol=$symbol&interval=15m&limit=120"))
                val closes = (0 until candles.length()).map { candles.getJSONArray(it).getString(4).toDouble() }
                val last = closes.last()
                val e9 = ema(closes, 9)
                val e21 = ema(closes, 21)
                val e99 = ema(closes, 99)
                val rsi = rsi(closes, 14)
                val macdUp = ema(closes, 12) > ema(closes, 26)
                val longVotes = listOf(e9 > e21, e21 > e99, rsi in 50.0..68.0, macdUp).count { it }
                val shortVotes = listOf(e9 < e21, e21 < e99, rsi in 32.0..50.0, !macdUp).count { it }
                val (signal, votes, note) = when {
                    longVotes >= 3 -> Triple("LONG", longVotes, "توافق مؤشرات صعودية")
                    shortVotes >= 3 -> Triple("SHORT", shortVotes, "توافق مؤشرات هبوطية")
                    else -> Triple("انتظار", maxOf(longVotes, shortVotes), "المؤشرات غير متوافقة")
                }
                // This is a rules score, not a probability or guaranteed win rate.
                val quality = if (signal == "انتظار") 0 else votes * 25
                CoinSignal(symbol.removeSuffix("USDT"), last, change, signal, quality, rsi, e9, e21, e99, note)
            }.getOrNull()
        }.sortedWith(compareByDescending<CoinSignal> { it.quality }.thenByDescending { abs(it.change24h) })
    }

    private fun ema(values: List<Double>, period: Int): Double {
        val k = 2.0 / (period + 1.0)
        var result = values.take(period).average()
        for (v in values.drop(period)) result = v * k + result * (1 - k)
        return result
    }

    private fun rsi(values: List<Double>, period: Int): Double {
        val changes = values.zipWithNext { a, b -> b - a }.takeLast(period)
        val gains = changes.filter { it > 0 }.sum() / period
        val losses = -changes.filter { it < 0 }.sum() / period
        if (losses == 0.0) return 100.0
        val rs = gains / losses
        return 100.0 - (100.0 / (1.0 + rs))
    }
}

@Composable
fun TraderApp() {
    val scope = rememberCoroutineScope()
    var signals by remember { mutableStateOf<List<CoinSignal>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var updated by remember { mutableStateOf("لم يتم التحديث بعد") }

    suspend fun refresh() {
        loading = true
        error = null
        try {
            signals = MarketRepository().loadTopSignals()
            updated = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
            if (signals.isEmpty()) error = "لم تصل بيانات كافية. حاول التحديث لاحقاً."
        } catch (e: Exception) {
            error = "تعذر جلب البيانات: ${e.message ?: "تحقق من الإنترنت"}"
        } finally { loading = false }
    }

    LaunchedEffect(Unit) { refresh() }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, background = Bg, surface = Panel, onBackground = Color.White,
        onSurface = Color.White
    )) {
        Column(Modifier.fillMaxSize().background(Bg).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()) {
                Column {
                    Text("AI CRYPTO TRADER", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black)
                    Text("PRO  •  لوحة التحليل الذكي", color = Accent, fontSize = 12.sp)
                }
                IconButton(onClick = { scope.launch { refresh() } }, enabled = !loading) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث", tint = Accent)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard("رأس المال التجريبي", "$200", Modifier.weight(1f))
                MetricCard("الرافعة", "10x", Modifier.weight(1f))
                MetricCard("السوق", "USDT", Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("محرك الإشارات", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("EMA 9 / 21 / 99  •  RSI  •  MACD  •  15m", color = Muted, fontSize = 11.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("الترتيب حسب حجم التداول خلال 24 ساعة؛ أفضل 20 زوج USDT متاحاً من مصدر البيانات.",
                        color = Muted, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("العملات والإشارات", color = Color.White, fontWeight = FontWeight.Bold)
                Text("آخر تحديث: $updated", color = Muted, fontSize = 10.sp)
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            error?.let {
                Text(it, color = Red, fontSize = 12.sp, modifier = Modifier.padding(vertical = 10.dp))
            }
            if (!loading && signals.isEmpty() && error == null) {
                Text("جارٍ تحميل بيانات السوق...", color = Muted, modifier = Modifier.padding(16.dp))
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f).padding(top = 10.dp)) {
                items(signals) { item -> SignalCard(item) }
            }
            Text("تنبيه: الإشارات تحليل آلي تجريبي وليست توصيات مضمونة. لا توجد صفقات حقيقية أو ربط بحساب تداول.",
                color = Muted, fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(label, color = Muted, fontSize = 10.sp)
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
}

@Composable
fun SignalCard(item: CoinSignal) {
    val signalColor = when (item.signal) { "LONG" -> Accent; "SHORT" -> Red; else -> Muted }
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()) {
                Text("${item.symbol}/USDT", color = Color.White, fontWeight = FontWeight.Bold)
                Text(item.signal, color = signalColor, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("السعر: ${"%.6f".format(item.price)}", color = Color.White, fontSize = 12.sp)
                Text("24h: ${"%.2f".format(item.change24h)}%", color = if (item.change24h >= 0) Accent else Red, fontSize = 12.sp)
            }
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("RSI: ${"%.1f".format(item.rsi)}", color = Muted, fontSize = 11.sp)
                Text(if (item.signal == "انتظار") "لا توجد إشارة" else "توافق الشروط: ${item.quality}%", color = signalColor, fontSize = 11.sp)
            }
            Text(item.note, color = Muted, fontSize = 10.sp)
        }
    }
}
