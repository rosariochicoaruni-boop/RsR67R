package mz.caderneta.gastos

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

/**
 * Leitura de SMS de movimentos (e-Mola, M-Pesa, banco).
 * As mensagens ficam numa fila só neste telemóvel; a Caderneta lê-a ao abrir
 * e cria os lançamentos. Nada é enviado para fora.
 */
object SmsLeitor {
    private const val PREFS = "sms"
    private const val CANAL = "movimentos_sms"
    private const val ID_NOTIFICACAO = 2001
    private const val MAX_FILA = 300

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun ativo(ctx: Context) = prefs(ctx).getBoolean("ativo", false)
    fun definir(ctx: Context, ativo: Boolean) = prefs(ctx).edit().putBoolean("ativo", ativo).apply()

    /** Notificação a cada SMS lida: desligada por omissão (a SMS do M-Pesa/e-Mola já avisa). */
    fun aviso(ctx: Context) = prefs(ctx).getBoolean("aviso", false)
    fun definirAviso(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("aviso", on).apply()

    /** Só interessam mensagens com um valor em MT e um saldo, ou de um remetente conhecido. */
    fun relevante(remetente: String, corpo: String): Boolean {
        val r = remetente.lowercase()
        val c = corpo.lowercase()
        if (c.contains("otp") && !c.contains("saldo")) return false
        val temValor = Regex("""\d\s?mt\b""").containsMatchIn(c)
        val conhecido = listOf("mola", "pesa", "movitel", "vodacom", "bci", "bim", "millennium", "standard", "absa", "moza", "banco", "fnb", "nedbank", "letshego", "ecobank")
            .any { r.contains(it) || c.contains(it) }
        return temValor && (conhecido || c.contains("saldo"))
    }

    @Synchronized
    fun guardar(ctx: Context, remetente: String, corpo: String, quando: Long) {
        val fila = try { JSONArray(prefs(ctx).getString("fila", "[]")) } catch (e: Exception) { JSONArray() }
        fila.put(JSONObject().put("from", remetente).put("body", corpo).put("ts", quando))
        val cortada = JSONArray()
        val inicio = maxOf(0, fila.length() - MAX_FILA)
        for (i in inicio until fila.length()) cortada.put(fila.get(i))
        prefs(ctx).edit().putString("fila", cortada.toString()).commit()
    }

    /** Lê e esvazia a fila de uma só vez (uma SMS que chegue a meio não se perde). */
    @Synchronized
    fun tirar(ctx: Context): String {
        val fila = prefs(ctx).getString("fila", "[]") ?: "[]"
        prefs(ctx).edit().putString("fila", "[]").commit()
        return fila
    }

    @Synchronized
    fun pendentes(ctx: Context): String = prefs(ctx).getString("fila", "[]") ?: "[]"

    @Synchronized
    fun limpar(ctx: Context) = prefs(ctx).edit().putString("fila", "[]").apply()

    /** Mensagens já recebidas nos últimos [dias] dias (para a primeira importação). */
    fun antigas(ctx: Context, dias: Int): String =
        desde(ctx, System.currentTimeMillis() - dias.coerceIn(1, 365) * 86_400_000L)

    /**
     * Mensagens da caixa de entrada recebidas depois de [desde] (ms).
     * Ao abrir a Caderneta volta a ver a caixa de entrada: assim não se perde nenhuma SMS
     * mesmo quando o Android não acordou a app (poupança de bateria, Xiaomi/Tecno/Itel, etc.).
     */
    fun desde(ctx: Context, desde: Long): String {
        val out = JSONArray()
        try {
            ctx.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} > ?", arrayOf(desde.toString()),
                "${Telephony.Sms.DATE} ASC",
            )?.use { c ->
                while (c.moveToNext() && out.length() < 1500) {
                    val de = c.getString(0) ?: ""
                    val corpo = c.getString(1) ?: ""
                    if (relevante(de, corpo)) out.put(JSONObject().put("from", de).put("body", corpo).put("ts", c.getLong(2)))
                }
            }
        } catch (e: Exception) {
            // sem permissão ou caixa de entrada indisponível: devolve lista vazia
        }
        return out.toString()
    }

    fun avisar(ctx: Context, remetente: String) {
        if (!aviso(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CANAL, "Movimentos lidos das SMS", NotificationManager.IMPORTANCE_LOW))
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val abrir = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, CANAL)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx)
        val n = b.setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Novo movimento: $remetente")
            .setContentText("Toque para ver na Caderneta e escolher a categoria.")
            .setContentIntent(abrir)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_NOTIFICACAO, n)
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!SmsLeitor.ativo(ctx)) return
        val partes = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        // Uma SMS longa chega em várias partes: juntar por remetente.
        val porRemetente = LinkedHashMap<String, StringBuilder>()
        var quando = System.currentTimeMillis()
        for (p in partes) {
            if (p == null) continue
            val de = p.originatingAddress ?: ""
            porRemetente.getOrPut(de) { StringBuilder() }.append(p.messageBody ?: "")
            quando = p.timestampMillis
        }
        for ((de, corpo) in porRemetente) {
            val texto = corpo.toString()
            if (SmsLeitor.relevante(de, texto)) {
                SmsLeitor.guardar(ctx, de, texto, quando)
                SmsLeitor.avisar(ctx, de)
            }
        }
    }
}
