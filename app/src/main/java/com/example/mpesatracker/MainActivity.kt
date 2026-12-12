 com.example.mpesatracker

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Telephony
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max

enum class TxCategory(val label: String, val shortCode: String) {
    EXPENSE("Sent / Paid", "OUT"),
    INCOME("Received", "IN"),
    WITHDRAW("Withdraw", "WD"),
    AIRTIME("Airtime", "AIR"),
    MSHWARI_SAVE("M-Shwari Save", "MS+"),
    MSHWARI_WITHDRAW("M-Shwari Out", "MS-"),
    FULIZA_BORROW("Fuliza Used", "FLZ"),
    FULIZA_REPAY("Fuliza Repaid", "PAY")
}

data class MpesaTx(
    val receipt: String, val category: TxCategory, val amount: Double, val fee: Double,
    val party: String, val timestampMs: Long, val mpesaBal: Double?, val mshwariBal: Double?, val fulizaOut: Double?
)

data class Summary(
    val todaySpent: Double, val todayIncome: Double, val monthSpent: Double, val monthIncome: Double,
    val monthFees: Double, val monthMshwariSaved: Double, val monthFulizaRepaid: Double,
    val latestMpesaBal: Double?, val latestMshwariBal: Double?, val latestFulizaOut: Double?, val txs: List<MpesaTx>
)

object MpesaParser {
    private val RECEIPT = Regex("""^([A-Z0-9]{8,12})\s+Confirmed\.""", RegexOption.IGNORE_CASE)
    private val FEE = Regex("""Transaction cost,?\s*Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MPESA_BAL = Regex("""(?:New )?M-PESA balance is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MSHWARI_BAL = Regex("""(?:new )?M-Shwari(?: account)? balance is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_USED = Regex("""Fuliza M-PESA amount is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_FEE = Regex("""Access fee charged Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_OUT = Regex("""Total Fuliza M-PESA outstanding amount is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MSHWARI_SAVE = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+transferred to M-Shwari""", RegexOption.IGNORE_CASE)
    private val MSHWARI_OUT = Regex("""transferred Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from your M-Shwari""", RegexOption.IGNORE_CASE)
    private val FULIZA_REPAY = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from your M-PESA has been used to (?:partially )?pay your Fuliza""", RegexOption.IGNORE_CASE)
    private val RECEIVED = Regex("""You have received Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val SENT_PAID = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+(?:sent to|paid to)\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val WITHDRAW = Regex("""Withdraw Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val AIRTIME = Regex("""You bought Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+of airtime""", RegexOption.IGNORE_CASE)

    private fun num(s: String?) = s?.replace(",", "")?.toDoubleOrNull() ?: 0.0

    fun parse(sender: String?, body: String, ts: Long): MpesaTx? {
        if (sender.isNullOrBlank() || sender.trim().uppercase().replace("-", "") != "MPESA") return null
        val t = body.trim()
        val receipt = RECEIPT.find(t)?.groupValues?.get(1)?.uppercase() ?: return null
        val fee = FEE.find(t)?.let { num(it.groupValues[1]) } ?: 0.0
        val mBal = MPESA_BAL.find(t)?.let { num(it.groupValues[1]) }
        val msBal = MSHWARI_BAL.find(t)?.let { num(it.groupValues[1]) }
        val fOut = FULIZA_OUT.find(t)?.let { num(it.groupValues[1]) }
        val fUsed = FULIZA_USED.find(t)?.let { num(it.groupValues[1]) }
        val fFee = FULIZA_FEE.find(t)?.let { num(it.groupValues[1]) } ?: 0.0

        MSHWARI_SAVE.find(t)?.let { return MpesaTx(receipt, TxCategory.MSHWARI_SAVE, num(it.groupValues[1]), fee, "M-Shwari Deposit", ts, mBal, msBal, fOut) }
        MSHWARI_OUT.find(t)?.let { return MpesaTx(receipt, TxCategory.MSHWARI_WITHDRAW, num(it.groupValues[1]), fee, "M-Shwari Withdrawal", ts, mBal, msBal, fOut) }
        FULIZA_REPAY.find(t)?.let { return MpesaTx(receipt, TxCategory.FULIZA_REPAY, num(it.groupValues[1]), 0.0, "Fuliza Repayment", ts, mBal, msBal, fOut) }
        RECEIVED.find(t)?.let { return MpesaTx(receipt, TxCategory.INCOME, num(it.groupValues[1]), 0.0, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        WITHDRAW.find(t)?.let { return MpesaTx(receipt, TxCategory.WITHDRAW, num(it.groupValues[1]), fee + fFee, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        AIRTIME.find(t)?.let { return MpesaTx(receipt, TxCategory.AIRTIME, num(it.groupValues[1]), fee, "Airtime", ts, mBal, msBal, fOut) }
        SENT_PAID.find(t)?.let { return MpesaTx(receipt, TxCategory.EXPENSE, num(it.groupValues[1]), fee + fFee, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        if (fUsed != null && fUsed > 0.0) return MpesaTx(receipt, TxCategory.FULIZA_BORROW, fUsed, fFee, "Fuliza M-PESA", ts, mBal, msBal, fOut)
        return null
    }

    fun load(ctx: Context): Summary {
        val now = Calendar.getInstance()
        val startDay = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val startMonth = (now.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val sevenDaysAgo = startDay - 6L * 24 * 60 * 60 * 1000
        val queryStart = minOf(startMonth, sevenDaysAgo)
        val txs = mutableListOf<MpesaTx>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?", arrayOf(queryStart.toString()), "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            val a = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val b = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val d = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            while (c.moveToNext()) {
                val p = parse(c.getString(a), c.getString(b) ?: continue, c.getLong(d)) ?: continue
                if (seen.add(p.receipt)) txs.add(p)
            }
        }
        var tSpent = 0.0; var tIn = 0.0; var mSpent = 0.0; var mIn = 0.0; var mFees = 0.0; var mSave = 0.0; var mRepay = 0.0
        var lMpesa: Double? = null; var lMshwari: Double? = null; var lFuliza: Double? = null
        for (tx in txs) {
            if (lMpesa == null && tx.mpesaBal != null) lMpesa = tx.mpesaBal
            if (lMshwari == null && tx.mshwariBal != null) lMshwari = tx.mshwariBal
            if (lFuliza == null && tx.fulizaOut != null) lFuliza = tx.fulizaOut
            if (tx.timestampMs >= startMonth) {
                mFees += tx.fee
                when (tx.category) {
                    TxCategory.EXPENSE, TxCategory.WITHDRAW, TxCategory.AIRTIME -> { mSpent += tx.amount; if (tx.timestampMs >= startDay) tSpent += tx.amount + tx.fee }
                    TxCategory.INCOME -> { mIn += tx.amount; if (tx.timestampMs >= startDay) tIn += tx.amount }
                    TxCategory.MSHWARI_SAVE -> mSave += tx.amount
                    TxCategory.FULIZA_REPAY -> mRepay += tx.amount
                    else -> {}
                }
            }
        }
        return Summary(tSpent, tIn, mSpent, mIn, mFees, mSave, mRepay, lMpesa, lMshwari, lFuliza, txs)
    }
}

class InOutBarChartView(context: Context) : View(context) {
    private val inTotals = DoubleArray(7)
    private val outTotals = DoubleArray(7)
    private val dayLabels = Array(7) { "" }
    private var animProgress = 1f

    private val inPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
    private val outPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F43F5E") }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0"); strokeWidth = 2f }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B"); textAlign = Paint.Align.CENTER; textSize = 26f
    }
    private val rect = RectF()

    fun setData(txs: List<MpesaTx>) {
        inTotals.fill(0.0); outTotals.fill(0.0)
        val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
        val base = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val dayStarts = LongArray(7)
        for (i in 0..6) {
            val c = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i - 6) }
            dayStarts[i] = c.timeInMillis
            dayLabels[i] = dayFmt.format(c.time)
        }
        for (tx in txs) {
            for (i in 0..6) {
                val end = dayStarts[i] + 24L * 60 * 60 * 1000
                if (tx.timestampMs in dayStarts[i] until end) {
                    when (tx.category) {
                        TxCategory.INCOME -> inTotals[i] += tx.amount
                        TxCategory.EXPENSE, TxCategory.WITHDRAW, TxCategory.AIRTIME -> outTotals[i] += tx.amount + tx.fee
                        else -> {}
                    }
                    break
                }
            }
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 750L; interpolator = DecelerateInterpolator()
            addUpdateListener { animProgress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bottomPad = 42f; val topPad = 14f
        val chartH = h - bottomPad - topPad
        val maxVal = max(100.0, max(inTotals.maxOrNull() ?: 0.0, outTotals.maxOrNull() ?: 0.0))

        canvas.drawLine(0f, topPad + chartH, w, topPad + chartH, gridPaint)
        canvas.drawLine(0f, topPad + chartH * 0.5f, w, topPad + chartH * 0.5f, gridPaint)

        val groupW = w / 7f
        val barW = (groupW * 0.28f).coerceAtLeast(8f)
        val gap = 4f
        val radius = 8f

        for (i in 0..6) {
            val cx = groupW * i + groupW / 2f
            val inH = ((inTotals[i] / maxVal) * chartH * animProgress).toFloat()
            val outH = ((outTotals[i] / maxVal) * chartH * animProgress).toFloat()

            if (inH > 1f) {
                rect.set(cx - barW - gap / 2f, topPad + chartH - inH, cx - gap / 2f, topPad + chartH)
                canvas.drawRoundRect(rect, radius, radius, inPaint)
            }
            if (outH > 1f) {
                rect.set(cx + gap / 2f, topPad + chartH - outH, cx + barW + gap / 2f, topPad + chartH)
                canvas.drawRoundRect(rect, radius, radius, outPaint)
            }
            canvas.drawText(dayLabels[i], cx, h - 10f, labelPaint)
        }
    }
}

class TxAdapter(private val dp: (Int) -> Int) : RecyclerView.Adapter<TxAdapter.VH>() {
    private var items = listOf<MpesaTx>()
    private var lastPos = -1
    private val dateFmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
    private val numFmt = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }

    fun submit(list: List<MpesaTx>) { items = list; lastPos = -1; notifyDataSetChanged() }

    class VH(val row: LinearLayout, val badge: TextView, val party: TextView, val meta: TextView, val amt: TextView) : RecyclerView.ViewHolder(row)

    override fun onCreateViewHolder(p: ViewGroup, vt: Int): VH {
        val ctx = p.context
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(dp(1), Color.parseColor("#E2E8F0")); cornerRadius = dp(16).toFloat() }
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        val badge = TextView(ctx).apply {
            gravity = Gravity.CENTER; textSize = 11f; setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
        }
        val mid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val party = TextView(ctx).apply { textSize = 14f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) }
        val meta = TextView(ctx).apply { textSize = 11f; setTextColor(Color.parseColor("#64748B")) }
        mid.addView(party); mid.addView(meta)
        val amt = TextView(ctx).apply { textSize = 14f; setTypeface(null, Typeface.BOLD) }
        row.addView(badge); row.addView(mid); row.addView(amt)
        return VH(row, badge, party, meta, amt)
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        val tx = items[pos]
        h.badge.text = tx.category.shortCode
        h.party.text = tx.party
        h.meta.text = "${tx.category.label} • ${dateFmt.format(Date(tx.timestampMs))} • ${tx.receipt}"
        val (fg, bg) = when (tx.category) {
            TxCategory.INCOME -> "#15803D" to "#DCFCE7"
            TxCategory.MSHWARI_SAVE -> "#0369A1" to "#DBEAFE"
            TxCategory.MSHWARI_WITHDRAW -> "#0F766E" to "#CCFBF1"
            TxCategory.FULIZA_BORROW, TxCategory.FULIZA_REPAY -> "#B45309" to "#FEF3C7"
            TxCategory.WITHDRAW -> "#7E22CE" to "#F3E8FF"
            TxCategory.AIRTIME -> "#4338CA" to "#E0E7FF"
            TxCategory.EXPENSE -> "#BE123C" to "#FFE4E6"
        }
        h.badge.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(bg)) }
        h.badge.setTextColor(Color.parseColor(fg))
        val sign = if (tx.category == TxCategory.INCOME || tx.category == TxCategory.MSHWARI_WITHDRAW) "+" else "-"
        val fee = if (tx.fee > 0) " (fee ${numFmt.format(tx.fee)})" else ""
        h.amt.text = "${sign}Ksh ${numFmt.format(tx.amount)}$fee"
        h.amt.setTextColor(Color.parseColor(fg))

        if (pos > lastPos) {
            lastPos = pos
            h.row.alpha = 0f; h.row.translationY = 48f
            h.row.animate().alpha(1f).translationY(0f).setDuration(320L).setStartDelay(pos.coerceAtMost(8) * 40L).setInterpolator(DecelerateInterpolator()).start()
        } else { h.row.alpha = 1f; h.row.translationY = 0f }
    }

    override fun getItemCount() = items.size
}

class MainActivity : AppCompatActivity() {
    private lateinit var heroCard: LinearLayout
    private lateinit var cSpent: LinearLayout
    private lateinit var tvBal: TextView
    private lateinit var tvMonth: TextView
    private lateinit var tvSpentLabel: TextView
    private lateinit var tvSpent: TextView
    private lateinit var tvIn: TextView
    private lateinit var tvMshwariLabel: TextView
    private lateinit var tvMshwari: TextView
    private lateinit var tvFuliza: TextView
    private lateinit var pbGoal: ProgressBar
    private lateinit var barChart: InOutBarChartView
    private lateinit var adapter: TxAdapter
    private lateinit var filters: List<Button>
    private var last: Summary? = null
    private val numFmt = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun card(bg: String, border: String, r: Int = 16) = GradientDrawable().apply {
        setColor(Color.parseColor(bg)); setStroke(dp(1), Color.parseColor(border)); cornerRadius = dp(r).toFloat()
    }

    private fun prefs() = getSharedPreferences("mpesa_tracker_prefs", Context.MODE_PRIVATE)
    private fun getGoal() = prefs().getFloat("mshwari_goal", 3000f).toDouble()
    private fun getDailyLimit() = prefs().getFloat("daily_limit", 0f).toDouble()

    private val smsLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) refresh() else Toast.makeText(this, "Enable 'Allow restricted settings' in App Info -> 3 dots for SMS access.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F1F5F9"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "M-PESA Tracker"; textSize = 21f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnScan = Button(this).apply {
            text = "Scan SMS"; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#059669"))
            setOnClickListener { v ->
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).withEndAction { v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start() }.start()
                checkAndLoad()
            }
        }
        top.addView(title); top.addView(btnScan)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#065F46"), Color.parseColor("#059669"), Color.parseColor("#0D9488"))).apply { cornerRadius = dp(18).toFloat() }
        }
        heroCard.addView(TextView(this).apply { text = "M-PESA BALANCE"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#A7F3D0")) })
        tvBal = TextView(this).apply { text = "Ksh --"; textSize = 26f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) }
        tvMonth = TextView(this).apply { text = "Month Out: Ksh 0"; textSize = 12f; setTextColor(Color.parseColor("#ECFDF5")) }
        heroCard.addView(tvBal); heroCard.addView(tvMonth)
        root.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cSpent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#FFF1F2", "#FECDD3"); setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { promptNumber("Daily Spending Limit (Ksh)", "Enter 0 to turn off", getDailyLimit()) { v -> prefs().edit().putFloat("daily_limit", v.toFloat()).apply(); refresh() } }
        }
        tvSpentLabel = TextView(this).apply { text = "TODAY SPENT (TAP LIMIT)"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#BE123C")) }
        tvSpent = TextView(this).apply { text = "Ksh 0"; textSize = 17f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#9F1239")) }
        cSpent.addView(tvSpentLabel); cSpent.addView(tvSpent)

        val cIn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#ECFDF5", "#A7F3D0"); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        cIn.addView(TextView(this).apply { text = "TODAY RECEIVED"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#047857")) })
        tvIn = TextView(this).apply { text = "Ksh 0"; textSize = 17f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#065F46")) }
        cIn.addView(tvIn)
        row1.addView(cSpent, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        row1.addView(cIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cMs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#EFF6FF", "#BFDBFE"); setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { promptNumber("Monthly M-Shwari Goal (Ksh)", "e.g. 3000 or 5000", getGoal()) { v -> if (v > 0) { prefs().edit().putFloat("mshwari_goal", v.toFloat()).apply(); refresh() } } }
        }
        tvMshwariLabel = TextView(this).apply { text = "M-SHWARI (TAP GOAL)"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0369A1")) }
        tvMshwari = TextView(this).apply { text = "Ksh 0 saved"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0C4A6E")) }
        pbGoal = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = ColorStateList.valueOf(Color.parseColor("#0284C7")); progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#BAE6FD"))
        }
        cMs.addView(tvMshwariLabel); cMs.addView(tvMshwari); cMs.addView(pbGoal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(4) })

        val cFl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#FFFBEB", "#FDE68A"); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        cFl.addView(TextView(this).apply { text = "FULIZA STATUS"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#B45309")) })
        tvFuliza = TextView(this).apply { text = "Owed: Ksh 0"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#78350F")) }
        cFl.addView(tvFuliza)
        row2.addView(cMs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        row2.addView(cFl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        // 7-Day Money In vs Money Out Graph Card
        val chartCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#FFFFFF", "#E2E8F0"); setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        val chartHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chartHeader.addView(TextView(this).apply {
            text = "7-DAY CASHFLOW"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        chartHeader.addView(TextView(this).apply { text = "● In   "; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#10B981")) })
        chartHeader.addView(TextView(this).apply { text = "● Out"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#F43F5E")) })
        chartCard.addView(chartHeader)
        barChart = InOutBarChartView(this)
        chartCard.addView(barChart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(105)).apply { topMargin = dp(4) })
        root.addView(chartCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bAll = Button(this).apply { text = "All"; textSize = 12f }
        val bToday = Button(this).apply { text = "Today"; textSize = 12f }
        val bMs = Button(this).apply { text = "M-Shwari"; textSize = 12f }
        val bFl = Button(this).apply { text = "Fuliza"; textSize = 12f }
        filters = listOf(bAll, bToday, bMs, bFl)
        filters.forEach { b -> fRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) }) }
        val hScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fRow) }
        root.addView(hScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@MainActivity); adapter = TxAdapter(::dp).also { this@MainActivity.adapter = it } }
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        bAll.setOnClickListener { filter("ALL", bAll) }
        bToday.setOnClickListener { filter("TODAY", bToday) }
        bMs.setOnClickListener { filter("MSHWARI", bMs) }
        bFl.setOnClickListener { filter("FULIZA", bFl) }
        highlight(bAll)

        heroCard.alpha = 0f; heroCard.translationY = 36f
        heroCard.animate().alpha(1f).translationY(0f).setDuration(450L).setInterpolator(DecelerateInterpolator()).start()
        checkAndLoad()
    }

    private fun promptNumber(title: String, hint: String, current: Double, onSave: (Double) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            this.hint = hint
            if (current > 0) setText(current.toInt().toString())
        }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("Save") { _, _ -> onSave(input.text.toString().toDoubleOrNull() ?: 0.0) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun countUp(tv: TextView, value: Double) {
        ValueAnimator.ofFloat(0f, value.toFloat()).apply {
            duration = 700L; interpolator = DecelerateInterpolator()
            addUpdateListener { tv.text = "Ksh ${numFmt.format((it.animatedValue as Float).toDouble())}" }
            start()
        }
    }

    private fun checkAndLoad() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) refresh()
        else smsLauncher.launch(Manifest.permission.READ_SMS)
    }

    private fun refresh() {
        val s = MpesaParser.load(this); last = s
        if (s.latestMpesaBal != null) countUp(tvBal, s.latestMpesaBal) else tvBal.text = "Ksh --"
        countUp(tvSpent, s.todaySpent); countUp(tvIn, s.todayIncome)
        tvMonth.text = "Month Out: Ksh ${numFmt.format(s.monthSpent)}  •  In: Ksh ${numFmt.format(s.monthIncome)}  •  Fees: Ksh ${numFmt.format(s.monthFees)}"

        val limit = getDailyLimit()
        if (limit > 0 && s.todaySpent >= limit) {
            cSpent.background = card("#FEE2E2", "#EF4444")
            tvSpentLabel.text = "OVER LIMIT (KSH ${numFmt.format(limit)})"
            Toast.makeText(this, "Daily limit of Ksh ${numFmt.format(limit)} reached!", Toast.LENGTH_LONG).show()
        } else if (limit > 0) {
            cSpent.background = card("#FFF1F2", "#FECDD3")
            tvSpentLabel.text = "TODAY SPENT (LIMIT ${numFmt.format(limit)})"
        } else {
            cSpent.background = card("#FFF1F2", "#FECDD3")
            tvSpentLabel.text = "TODAY SPENT (TAP LIMIT)"
        }

        val goal = getGoal()
        tvMshwariLabel.text = "M-SHWARI (GOAL ${numFmt.format(goal)})"
        val msBal = s.latestMshwariBal?.let { "Bal Ksh ${numFmt.format(it)}" } ?: "Bal --"
        tvMshwari.text = "Ksh ${numFmt.format(s.monthMshwariSaved)} saved ($msBal)"
        val pct = ((s.monthMshwariSaved / goal.coerceAtLeast(1.0)) * 100.0).toInt().coerceIn(0, 100)
        ObjectAnimator.ofInt(pbGoal, "progress", 0, pct).apply { duration = 800L; interpolator = DecelerateInterpolator(); start() }

        val fl = s.latestFulizaOut?.let { "Ksh ${numFmt.format(it)}" } ?: "Ksh 0"
        tvFuliza.text = "Owed: $fl  •  Repaid: Ksh ${numFmt.format(s.monthFulizaRepaid)}"

        barChart.setData(s.txs)
        adapter.submit(s.txs)
    }

    private fun highlight(active: Button) {
        filters.forEach { b ->
            b.setBackgroundColor(if (b == active) Color.parseColor("#059669") else Color.parseColor("#E2E8F0"))
            b.setTextColor(if (b == active) Color.WHITE else Color.parseColor("#334155"))
        }
    }

    private fun filter(type: String, btn: Button) {
        highlight(btn)
        val txs = last?.txs ?: return
        val startDay = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        adapter.submit(when (type) {
            "TODAY" -> txs.filter { it.timestampMs >= startDay }
            "MSHWARI" -> txs.filter { it.category == TxCategory.MSHWARI_SAVE || it.category == TxCategory.MSHWARI_WITHDRAW }
            "FULIZA" -> txs.filter { it.category == TxCategory.FULIZA_BORROW || it.category == TxCategory.FULIZA_REPAY || (it.fulizaOut ?: 0.0) > 0.0 }
            else -> txs
        })
    }
}
 com.example.mpesatracker

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Telephony
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max

enum class TxCategory(val label: String, val shortCode: String) {
    EXPENSE("Sent / Paid", "OUT"),
    INCOME("Received", "IN"),
    WITHDRAW("Withdraw", "WD"),
    AIRTIME("Airtime", "AIR"),
    MSHWARI_SAVE("M-Shwari Save", "MS+"),
    MSHWARI_WITHDRAW("M-Shwari Out", "MS-"),
    FULIZA_BORROW("Fuliza Used", "FLZ"),
    FULIZA_REPAY("Fuliza Repaid", "PAY")
}

data class MpesaTx(
    val receipt: String, val category: TxCategory, val amount: Double, val fee: Double,
    val party: String, val timestampMs: Long, val mpesaBal: Double?, val mshwariBal: Double?, val fulizaOut: Double?
)

data class Summary(
    val todaySpent: Double, val todayIncome: Double, val monthSpent: Double, val monthIncome: Double,
    val monthFees: Double, val monthMshwariSaved: Double, val monthFulizaRepaid: Double,
    val latestMpesaBal: Double?, val latestMshwariBal: Double?, val latestFulizaOut: Double?, val txs: List<MpesaTx>
)

object MpesaParser {
    private val RECEIPT = Regex("""^([A-Z0-9]{8,12})\s+Confirmed\.""", RegexOption.IGNORE_CASE)
    private val FEE = Regex("""Transaction cost,?\s*Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MPESA_BAL = Regex("""(?:New )?M-PESA balance is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MSHWARI_BAL = Regex("""(?:new )?M-Shwari(?: account)? balance is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_USED = Regex("""Fuliza M-PESA amount is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_FEE = Regex("""Access fee charged Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val FULIZA_OUT = Regex("""Total Fuliza M-PESA outstanding amount is Ksh\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MSHWARI_SAVE = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+transferred to M-Shwari""", RegexOption.IGNORE_CASE)
    private val MSHWARI_OUT = Regex("""transferred Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from your M-Shwari""", RegexOption.IGNORE_CASE)
    private val FULIZA_REPAY = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from your M-PESA has been used to (?:partially )?pay your Fuliza""", RegexOption.IGNORE_CASE)
    private val RECEIVED = Regex("""You have received Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val SENT_PAID = Regex("""Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+(?:sent to|paid to)\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val WITHDRAW = Regex("""Withdraw Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+from\s+([^.\n]+?)(?:\s+on\s+|\.)""", RegexOption.IGNORE_CASE)
    private val AIRTIME = Regex("""You bought Ksh\s*([\d,]+(?:\.\d{1,2})?)\s+of airtime""", RegexOption.IGNORE_CASE)

    private fun num(s: String?) = s?.replace(",", "")?.toDoubleOrNull() ?: 0.0

    fun parse(sender: String?, body: String, ts: Long): MpesaTx? {
        if (sender.isNullOrBlank() || sender.trim().uppercase().replace("-", "") != "MPESA") return null
        val t = body.trim()
        val receipt = RECEIPT.find(t)?.groupValues?.get(1)?.uppercase() ?: return null
        val fee = FEE.find(t)?.let { num(it.groupValues[1]) } ?: 0.0
        val mBal = MPESA_BAL.find(t)?.let { num(it.groupValues[1]) }
        val msBal = MSHWARI_BAL.find(t)?.let { num(it.groupValues[1]) }
        val fOut = FULIZA_OUT.find(t)?.let { num(it.groupValues[1]) }
        val fUsed = FULIZA_USED.find(t)?.let { num(it.groupValues[1]) }
        val fFee = FULIZA_FEE.find(t)?.let { num(it.groupValues[1]) } ?: 0.0

        MSHWARI_SAVE.find(t)?.let { return MpesaTx(receipt, TxCategory.MSHWARI_SAVE, num(it.groupValues[1]), fee, "M-Shwari Deposit", ts, mBal, msBal, fOut) }
        MSHWARI_OUT.find(t)?.let { return MpesaTx(receipt, TxCategory.MSHWARI_WITHDRAW, num(it.groupValues[1]), fee, "M-Shwari Withdrawal", ts, mBal, msBal, fOut) }
        FULIZA_REPAY.find(t)?.let { return MpesaTx(receipt, TxCategory.FULIZA_REPAY, num(it.groupValues[1]), 0.0, "Fuliza Repayment", ts, mBal, msBal, fOut) }
        RECEIVED.find(t)?.let { return MpesaTx(receipt, TxCategory.INCOME, num(it.groupValues[1]), 0.0, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        WITHDRAW.find(t)?.let { return MpesaTx(receipt, TxCategory.WITHDRAW, num(it.groupValues[1]), fee + fFee, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        AIRTIME.find(t)?.let { return MpesaTx(receipt, TxCategory.AIRTIME, num(it.groupValues[1]), fee, "Airtime", ts, mBal, msBal, fOut) }
        SENT_PAID.find(t)?.let { return MpesaTx(receipt, TxCategory.EXPENSE, num(it.groupValues[1]), fee + fFee, it.groupValues[2].trim(), ts, mBal, msBal, fOut) }
        if (fUsed != null && fUsed > 0.0) return MpesaTx(receipt, TxCategory.FULIZA_BORROW, fUsed, fFee, "Fuliza M-PESA", ts, mBal, msBal, fOut)
        return null
    }

    fun load(ctx: Context): Summary {
        val now = Calendar.getInstance()
        val startDay = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val startMonth = (now.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val sevenDaysAgo = startDay - 6L * 24 * 60 * 60 * 1000
        val queryStart = minOf(startMonth, sevenDaysAgo)
        val txs = mutableListOf<MpesaTx>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?", arrayOf(queryStart.toString()), "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            val a = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val b = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val d = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            while (c.moveToNext()) {
                val p = parse(c.getString(a), c.getString(b) ?: continue, c.getLong(d)) ?: continue
                if (seen.add(p.receipt)) txs.add(p)
            }
        }
        var tSpent = 0.0; var tIn = 0.0; var mSpent = 0.0; var mIn = 0.0; var mFees = 0.0; var mSave = 0.0; var mRepay = 0.0
        var lMpesa: Double? = null; var lMshwari: Double? = null; var lFuliza: Double? = null
        for (tx in txs) {
            if (lMpesa == null && tx.mpesaBal != null) lMpesa = tx.mpesaBal
            if (lMshwari == null && tx.mshwariBal != null) lMshwari = tx.mshwariBal
            if (lFuliza == null && tx.fulizaOut != null) lFuliza = tx.fulizaOut
            if (tx.timestampMs >= startMonth) {
                mFees += tx.fee
                when (tx.category) {
                    TxCategory.EXPENSE, TxCategory.WITHDRAW, TxCategory.AIRTIME -> { mSpent += tx.amount; if (tx.timestampMs >= startDay) tSpent += tx.amount + tx.fee }
                    TxCategory.INCOME -> { mIn += tx.amount; if (tx.timestampMs >= startDay) tIn += tx.amount }
                    TxCategory.MSHWARI_SAVE -> mSave += tx.amount
                    TxCategory.FULIZA_REPAY -> mRepay += tx.amount
                    else -> {}
                }
            }
        }
        return Summary(tSpent, tIn, mSpent, mIn, mFees, mSave, mRepay, lMpesa, lMshwari, lFuliza, txs)
    }
}

class InOutBarChartView(context: Context) : View(context) {
    private val inTotals = DoubleArray(7)
    private val outTotals = DoubleArray(7)
    private val dayLabels = Array(7) { "" }
    private var animProgress = 1f

    private val inPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
    private val outPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F43F5E") }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0"); strokeWidth = 2f }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B"); textAlign = Paint.Align.CENTER; textSize = 26f
    }
    private val rect = RectF()

    fun setData(txs: List<MpesaTx>) {
        inTotals.fill(0.0); outTotals.fill(0.0)
        val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
        val base = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val dayStarts = LongArray(7)
        for (i in 0..6) {
            val c = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i - 6) }
            dayStarts[i] = c.timeInMillis
            dayLabels[i] = dayFmt.format(c.time)
        }
        for (tx in txs) {
            for (i in 0..6) {
                val end = dayStarts[i] + 24L * 60 * 60 * 1000
                if (tx.timestampMs in dayStarts[i] until end) {
                    when (tx.category) {
                        TxCategory.INCOME -> inTotals[i] += tx.amount
                        TxCategory.EXPENSE, TxCategory.WITHDRAW, TxCategory.AIRTIME -> outTotals[i] += tx.amount + tx.fee
                        else -> {}
                    }
                    break
                }
            }
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 750L; interpolator = DecelerateInterpolator()
            addUpdateListener { animProgress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bottomPad = 42f; val topPad = 14f
        val chartH = h - bottomPad - topPad
        val maxVal = max(100.0, max(inTotals.maxOrNull() ?: 0.0, outTotals.maxOrNull() ?: 0.0))

        canvas.drawLine(0f, topPad + chartH, w, topPad + chartH, gridPaint)
        canvas.drawLine(0f, topPad + chartH * 0.5f, w, topPad + chartH * 0.5f, gridPaint)

        val groupW = w / 7f
        val barW = (groupW * 0.28f).coerceAtLeast(8f)
        val gap = 4f
        val radius = 8f

        for (i in 0..6) {
            val cx = groupW * i + groupW / 2f
            val inH = ((inTotals[i] / maxVal) * chartH * animProgress).toFloat()
            val outH = ((outTotals[i] / maxVal) * chartH * animProgress).toFloat()

            if (inH > 1f) {
                rect.set(cx - barW - gap / 2f, topPad + chartH - inH, cx - gap / 2f, topPad + chartH)
                canvas.drawRoundRect(rect, radius, radius, inPaint)
            }
            if (outH > 1f) {
                rect.set(cx + gap / 2f, topPad + chartH - outH, cx + barW + gap / 2f, topPad + chartH)
                canvas.drawRoundRect(rect, radius, radius, outPaint)
            }
            canvas.drawText(dayLabels[i], cx, h - 10f, labelPaint)
        }
    }
}

class TxAdapter(private val dp: (Int) -> Int) : RecyclerView.Adapter<TxAdapter.VH>() {
    private var items = listOf<MpesaTx>()
    private var lastPos = -1
    private val dateFmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
    private val numFmt = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }

    fun submit(list: List<MpesaTx>) { items = list; lastPos = -1; notifyDataSetChanged() }

    class VH(val row: LinearLayout, val badge: TextView, val party: TextView, val meta: TextView, val amt: TextView) : RecyclerView.ViewHolder(row)

    override fun onCreateViewHolder(p: ViewGroup, vt: Int): VH {
        val ctx = p.context
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(dp(1), Color.parseColor("#E2E8F0")); cornerRadius = dp(16).toFloat() }
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        val badge = TextView(ctx).apply {
            gravity = Gravity.CENTER; textSize = 11f; setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
        }
        val mid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val party = TextView(ctx).apply { textSize = 14f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) }
        val meta = TextView(ctx).apply { textSize = 11f; setTextColor(Color.parseColor("#64748B")) }
        mid.addView(party); mid.addView(meta)
        val amt = TextView(ctx).apply { textSize = 14f; setTypeface(null, Typeface.BOLD) }
        row.addView(badge); row.addView(mid); row.addView(amt)
        return VH(row, badge, party, meta, amt)
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        val tx = items[pos]
        h.badge.text = tx.category.shortCode
        h.party.text = tx.party
        h.meta.text = "${tx.category.label} • ${dateFmt.format(Date(tx.timestampMs))} • ${tx.receipt}"
        val (fg, bg) = when (tx.category) {
            TxCategory.INCOME -> "#15803D" to "#DCFCE7"
            TxCategory.MSHWARI_SAVE -> "#0369A1" to "#DBEAFE"
            TxCategory.MSHWARI_WITHDRAW -> "#0F766E" to "#CCFBF1"
            TxCategory.FULIZA_BORROW, TxCategory.FULIZA_REPAY -> "#B45309" to "#FEF3C7"
            TxCategory.WITHDRAW -> "#7E22CE" to "#F3E8FF"
            TxCategory.AIRTIME -> "#4338CA" to "#E0E7FF"
            TxCategory.EXPENSE -> "#BE123C" to "#FFE4E6"
        }
        h.badge.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(bg)) }
        h.badge.setTextColor(Color.parseColor(fg))
        val sign = if (tx.category == TxCategory.INCOME || tx.category == TxCategory.MSHWARI_WITHDRAW) "+" else "-"
        val fee = if (tx.fee > 0) " (fee ${numFmt.format(tx.fee)})" else ""
        h.amt.text = "${sign}Ksh ${numFmt.format(tx.amount)}$fee"
        h.amt.setTextColor(Color.parseColor(fg))

        if (pos > lastPos) {
            lastPos = pos
            h.row.alpha = 0f; h.row.translationY = 48f
            h.row.animate().alpha(1f).translationY(0f).setDuration(320L).setStartDelay(pos.coerceAtMost(8) * 40L).setInterpolator(DecelerateInterpolator()).start()
        } else { h.row.alpha = 1f; h.row.translationY = 0f }
    }

    override fun getItemCount() = items.size
}

class MainActivity : AppCompatActivity() {
    private lateinit var heroCard: LinearLayout
    private lateinit var cSpent: LinearLayout
    private lateinit var tvBal: TextView
    private lateinit var tvMonth: TextView
    private lateinit var tvSpentLabel: TextView
    private lateinit var tvSpent: TextView
    private lateinit var tvIn: TextView
    private lateinit var tvMshwariLabel: TextView
    private lateinit var tvMshwari: TextView
    private lateinit var tvFuliza: TextView
    private lateinit var pbGoal: ProgressBar
    private lateinit var barChart: InOutBarChartView
    private lateinit var adapter: TxAdapter
    private lateinit var filters: List<Button>
    private var last: Summary? = null
    private val numFmt = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun card(bg: String, border: String, r: Int = 16) = GradientDrawable().apply {
        setColor(Color.parseColor(bg)); setStroke(dp(1), Color.parseColor(border)); cornerRadius = dp(r).toFloat()
    }

    private fun prefs() = getSharedPreferences("mpesa_tracker_prefs", Context.MODE_PRIVATE)
    private fun getGoal() = prefs().getFloat("mshwari_goal", 3000f).toDouble()
    private fun getDailyLimit() = prefs().getFloat("daily_limit", 0f).toDouble()

    private val smsLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) refresh() else Toast.makeText(this, "Enable 'Allow restricted settings' in App Info -> 3 dots for SMS access.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F1F5F9"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "M-PESA Tracker"; textSize = 21f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnScan = Button(this).apply {
            text = "Scan SMS"; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#059669"))
            setOnClickListener { v ->
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).withEndAction { v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start() }.start()
                checkAndLoad()
            }
        }
        top.addView(title); top.addView(btnScan)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#065F46"), Color.parseColor("#059669"), Color.parseColor("#0D9488"))).apply { cornerRadius = dp(18).toFloat() }
        }
        heroCard.addView(TextView(this).apply { text = "M-PESA BALANCE"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#A7F3D0")) })
        tvBal = TextView(this).apply { text = "Ksh --"; textSize = 26f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) }
        tvMonth = TextView(this).apply { text = "Month Out: Ksh 0"; textSize = 12f; setTextColor(Color.parseColor("#ECFDF5")) }
        heroCard.addView(tvBal); heroCard.addView(tvMonth)
        root.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cSpent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#FFF1F2", "#FECDD3"); setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { promptNumber("Daily Spending Limit (Ksh)", "Enter 0 to turn off", getDailyLimit()) { v -> prefs().edit().putFloat("daily_limit", v.toFloat()).apply(); refresh() } }
        }
        tvSpentLabel = TextView(this).apply { text = "TODAY SPENT (TAP LIMIT)"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#BE123C")) }
        tvSpent = TextView(this).apply { text = "Ksh 0"; textSize = 17f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#9F1239")) }
        cSpent.addView(tvSpentLabel); cSpent.addView(tvSpent)

        val cIn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#ECFDF5", "#A7F3D0"); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        cIn.addView(TextView(this).apply { text = "TODAY RECEIVED"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#047857")) })
        tvIn = TextView(this).apply { text = "Ksh 0"; textSize = 17f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#065F46")) }
        cIn.addView(tvIn)
        row1.addView(cSpent, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        row1.addView(cIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cMs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#EFF6FF", "#BFDBFE"); setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { promptNumber("Monthly M-Shwari Goal (Ksh)", "e.g. 3000 or 5000", getGoal()) { v -> if (v > 0) { prefs().edit().putFloat("mshwari_goal", v.toFloat()).apply(); refresh() } } }
        }
        tvMshwariLabel = TextView(this).apply { text = "M-SHWARI (TAP GOAL)"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0369A1")) }
        tvMshwari = TextView(this).apply { text = "Ksh 0 saved"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0C4A6E")) }
        pbGoal = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = ColorStateList.valueOf(Color.parseColor("#0284C7")); progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#BAE6FD"))
        }
        cMs.addView(tvMshwariLabel); cMs.addView(tvMshwari); cMs.addView(pbGoal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(4) })

        val cFl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#FFFBEB", "#FDE68A"); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        cFl.addView(TextView(this).apply { text = "FULIZA STATUS"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#B45309")) })
        tvFuliza = TextView(this).apply { text = "Owed: Ksh 0"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#78350F")) }
        cFl.addView(tvFuliza)
        row2.addView(cMs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        row2.addView(cFl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        // 7-Day Money In vs Money Out Graph Card
        val chartCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card("#FFFFFF", "#E2E8F0"); setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        val chartHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chartHeader.addView(TextView(this).apply {
            text = "7-DAY CASHFLOW"; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        chartHeader.addView(TextView(this).apply { text = "● In   "; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#10B981")) })
        chartHeader.addView(TextView(this).apply { text = "● Out"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#F43F5E")) })
        chartCard.addView(chartHeader)
        barChart = InOutBarChartView(this)
        chartCard.addView(barChart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(105)).apply { topMargin = dp(4) })
        root.addView(chartCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bAll = Button(this).apply { text = "All"; textSize = 12f }
        val bToday = Button(this).apply { text = "Today"; textSize = 12f }
        val bMs = Button(this).apply { text = "M-Shwari"; textSize = 12f }
        val bFl = Button(this).apply { text = "Fuliza"; textSize = 12f }
        filters = listOf(bAll, bToday, bMs, bFl)
        filters.forEach { b -> fRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) }) }
        val hScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fRow) }
        root.addView(hScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@MainActivity); adapter = TxAdapter(::dp).also { this@MainActivity.adapter = it } }
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        bAll.setOnClickListener { filter("ALL", bAll) }
        bToday.setOnClickListener { filter("TODAY", bToday) }
        bMs.setOnClickListener { filter("MSHWARI", bMs) }
        bFl.setOnClickListener { filter("FULIZA", bFl) }
        highlight(bAll)

        heroCard.alpha = 0f; heroCard.translationY = 36f
        heroCard.animate().alpha(1f).translationY(0f).setDuration(450L).setInterpolator(DecelerateInterpolator()).start()
        checkAndLoad()
    }

    private fun promptNumber(title: String, hint: String, current: Double, onSave: (Double) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            this.hint = hint
            if (current > 0) setText(current.toInt().toString())
        }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("Save") { _, _ -> onSave(input.text.toString().toDoubleOrNull() ?: 0.0) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun countUp(tv: TextView, value: Double) {
        ValueAnimator.ofFloat(0f, value.toFloat()).apply {
            duration = 700L; interpolator = DecelerateInterpolator()
            addUpdateListener { tv.text = "Ksh ${numFmt.format((it.animatedValue as Float).toDouble())}" }
            start()
        }
    }

    private fun checkAndLoad() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) refresh()
        else smsLauncher.launch(Manifest.permission.READ_SMS)
    }

    private fun refresh() {
        val s = MpesaParser.load(this); last = s
        if (s.latestMpesaBal != null) countUp(tvBal, s.latestMpesaBal) else tvBal.text = "Ksh --"
        countUp(tvSpent, s.todaySpent); countUp(tvIn, s.todayIncome)
        tvMonth.text = "Month Out: Ksh ${numFmt.format(s.monthSpent)}  •  In: Ksh ${numFmt.format(s.monthIncome)}  •  Fees: Ksh ${numFmt.format(s.monthFees)}"

        val limit = getDailyLimit()
        if (limit > 0 && s.todaySpent >= limit) {
            cSpent.background = card("#FEE2E2", "#EF4444")
            tvSpentLabel.text = "OVER LIMIT (KSH ${numFmt.format(limit)})"
            Toast.makeText(this, "Daily limit of Ksh ${numFmt.format(limit)} reached!", Toast.LENGTH_LONG).show()
        } else if (limit > 0) {
            cSpent.background = card("#FFF1F2", "#FECDD3")
            tvSpentLabel.text = "TODAY SPENT (LIMIT ${numFmt.format(limit)})"
        } else {
            cSpent.background = card("#FFF1F2", "#FECDD3")
            tvSpentLabel.text = "TODAY SPENT (TAP LIMIT)"
        }

        val goal = getGoal()
        tvMshwariLabel.text = "M-SHWARI (GOAL ${numFmt.format(goal)})"
        val msBal = s.latestMshwariBal?.let { "Bal Ksh ${numFmt.format(it)}" } ?: "Bal --"
        tvMshwari.text = "Ksh ${numFmt.format(s.monthMshwariSaved)} saved ($msBal)"
        val pct = ((s.monthMshwariSaved / goal.coerceAtLeast(1.0)) * 100.0).toInt().coerceIn(0, 100)
        ObjectAnimator.ofInt(pbGoal, "progress", 0, pct).apply { duration = 800L; interpolator = DecelerateInterpolator(); start() }

        val fl = s.latestFulizaOut?.let { "Ksh ${numFmt.format(it)}" } ?: "Ksh 0"
        tvFuliza.text = "Owed: $fl  •  Repaid: Ksh ${numFmt.format(s.monthFulizaRepaid)}"

        barChart.setData(s.txs)
        adapter.submit(s.txs)
    }

    private fun highlight(active: Button) {
        filters.forEach { b ->
            b.setBackgroundColor(if (b == active) Color.parseColor("#059669") else Color.parseColor("#E2E8F0"))
            b.setTextColor(if (b == active) Color.WHITE else Color.parseColor("#334155"))
        }
    }

    private fun filter(type: String, btn: Button) {
        highlight(btn)
        val txs = last?.txs ?: return
        val startDay = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        adapter.submit(when (type) {
            "TODAY" -> txs.filter { it.timestampMs >= startDay }
            "MSHWARI" -> txs.filter { it.category == TxCategory.MSHWARI_SAVE || it.category == TxCategory.MSHWARI_WITHDRAW }
            "FULIZA" -> txs.filter { it.category == TxCategory.FULIZA_BORROW || it.category == TxCategory.FULIZA_REPAY || (it.fulizaOut ?: 0.0) > 0.0 }
            else -> txs
        })
    }
}
