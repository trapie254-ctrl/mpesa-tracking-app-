package com.example.mpesatracker

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Telephony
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
        val txs = mutableListOf<MpesaTx>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?", arrayOf(startMonth.toString()), "${Telephony.Sms.DATE} DESC"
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
            mFees += tx.fee
            when (tx.category) {
                TxCategory.EXPENSE, TxCategory.WITHDRAW, TxCategory.AIRTIME -> { mSpent += tx.amount; if (tx.timestampMs >= startDay) tSpent += tx.amount + tx.fee }
                TxCategory.INCOME -> { mIn += tx.amount; if (tx.timestampMs >= startDay) tIn += tx.amount }
                TxCategory.MSHWARI_SAVE -> mSave += tx.amount
                TxCategory.FULIZA_REPAY -> mRepay += tx.amount
                else -> {}
            }
        }
        return Summary(tSpent, tIn, mSpent, mIn, mFees, mSave, mRepay, lMpesa, lMshwari, lFuliza, txs)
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
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
    private lateinit var tvBal: TextView
    private lateinit var tvMonth: TextView
    private lateinit var tvSpent: TextView
    private lateinit var tvIn: TextView
    private lateinit var tvMshwari: TextView
    private lateinit var tvFuliza: TextView
    private lateinit var pbGoal: ProgressBar
    private lateinit var adapter: TxAdapter
    private lateinit var filters: List<Button>
    private var last: Summary? = null
    private val numFmt = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun card(bg: String, border: String, r: Int = 16) = GradientDrawable().apply {
        setColor(Color.parseColor(bg)); setStroke(dp(1), Color.parseColor(border)); cornerRadius = dp(r).toFloat()
    }

    private val smsLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) refresh() else Toast.makeText(this, "Enable 'Allow restricted settings' in App Info -> 3 dots for SMS access.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F1F5F9"))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "M-PESA Tracker"; textSize = 22f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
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
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#065F46"), Color.parseColor("#059669"), Color.parseColor("#0D9488"))).apply { cornerRadius = dp(20).toFloat() }
        }
        heroCard.addView(TextView(this).apply { text = "M-PESA BALANCE"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#A7F3D0")) })
        tvBal = TextView(this).apply { text = "Ksh --"; textSize = 28f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) }
        tvMonth = TextView(this).apply { text = "Month Out: Ksh 0"; textSize = 12f; setTextColor(Color.parseColor("#ECFDF5")) }
        heroCard.addView(tvBal); heroCard.addView(tvMonth)
        root.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cSpent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#FFF1F2", "#FECDD3"); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        cSpent.addView(TextView(this).apply { text = "TODAY SPENT"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#BE123C")) })
        tvSpent = TextView(this).apply { text = "Ksh 0"; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#9F1239")) }
        cSpent.addView(tvSpent)
        val cIn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#ECFDF5", "#A7F3D0"); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        cIn.addView(TextView(this).apply { text = "TODAY RECEIVED"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#047857")) })
        tvIn = TextView(this).apply { text = "Ksh 0"; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#065F46")) }
        cIn.addView(tvIn)
        row1.addView(cSpent, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        row1.addView(cIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cMs = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#EFF6FF", "#BFDBFE"); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        cMs.addView(TextView(this).apply { text = "M-SHWARI (GOAL 3K)"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0369A1")) })
        tvMshwari = TextView(this).apply { text = "Ksh 0 saved"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0C4A6E")) }
        pbGoal = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = ColorStateList.valueOf(Color.parseColor("#0284C7")); progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#BAE6FD"))
        }
        cMs.addView(tvMshwari); cMs.addView(pbGoal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(6) })
        val cFl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card("#FFFBEB", "#FDE68A"); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        cFl.addView(TextView(this).apply { text = "FULIZA STATUS"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#B45309")) })
        tvFuliza = TextView(this).apply { text = "Owed: Ksh 0"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#78350F")) }
        cFl.addView(tvFuliza)
        row2.addView(cMs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        row2.addView(cFl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bAll = Button(this).apply { text = "All"; textSize = 12f }
        val bToday = Button(this).apply { text = "Today"; textSize = 12f }
        val bMs = Button(this).apply { text = "M-Shwari"; textSize = 12f }
        val bFl = Button(this).apply { text = "Fuliza"; textSize = 12f }
        filters = listOf(bAll, bToday, bMs, bFl)
        filters.forEach { b -> fRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(8) }) }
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
        val msBal = s.latestMshwariBal?.let { "Bal Ksh ${numFmt.format(it)}" } ?: "Bal --"
        tvMshwari.text = "Ksh ${numFmt.format(s.monthMshwariSaved)} saved ($msBal)"
        val pct = ((s.monthMshwariSaved / 3000.0) * 100.0).toInt().coerceIn(0, 100)
        ObjectAnimator.ofInt(pbGoal, "progress", 0, pct).apply { duration = 800L; interpolator = DecelerateInterpolator(); start() }
        val fl = s.latestFulizaOut?.let { "Ksh ${numFmt.format(it)}" } ?: "Ksh 0"
        tvFuliza.text = "Owed: $fl  •  Repaid: Ksh ${numFmt.format(s.monthFulizaRepaid)}"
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
