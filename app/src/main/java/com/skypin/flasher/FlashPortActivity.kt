package com.skypin.flasher

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Halaman FLASH ROM PORT: memilih menu sesuai cara kerja file .bat paket HyperOS 4 untuk Poco X7 5G (malachite).
 * Ada dua menu, TANPA PILIHAN dan ADA PILIHAN. Isi setiap menu ada di FlashPortMenuActivity.
 * Halaman ini tidak memakai dan tidak mengubah FLASH FASTBOOT ROM.
 */
class FlashPortActivity : FlasherBase() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun openMenu(withChoices: Boolean) {
        startActivity(
            Intent(this, FlashPortMenuActivity::class.java)
                .putExtra(FlashPortMenuActivity.EXTRA_CHOICES, withChoices)
        )
    }

    /** Baris menu dengan garis neon. Bentuknya sama dengan baris menu di layar utama. */
    private fun menuRow(badge: String, title: String, sub: String, onClick: () -> Unit): LinearLayout {
        val p = pal()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = neonBorder(12, p.card)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = lp(top = 8)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        row.addView(textLine(badge, 12f, medium = true, color = p.accent).apply {
            gravity = Gravity.CENTER
            background = rounded(p.sub, 10, null)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(44))
        })
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        text.addView(textLine(title, 16f, medium = true, color = p.text))
        text.addView(textLine(sub, 13f, color = p.muted))
        row.addView(text)
        row.addView(textLine("›", 22f, color = p.muted))
        return row
    }

    private fun buildUi() {
        val p = pal()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }

        content.addView(backButton { finish() }.apply { minimumHeight = dp(32) })

        val title = textLine("FLASH ROM PORT", 22f, medium = true)
        applyNeonText(title)
        title.setPadding(0, dp(8), 0, 0)
        content.addView(title)

        val tgt = Session.target
        content.addView(
            caption(
                if (tgt != null) "${marketName(tgt.product)} · ${tgt.product}"
                else tr("Target belum dicek", "Target not checked yet")
            )
        )

        // Penjelasan singkat cara memilih menu
        val intro = box()
        intro.addView(caption(tr("cara memilih", "how to choose")))
        intro.addView(
            textLine(
                tr(
                    "Pilih menu yang sama dengan cara kerja file .bat di folder paket. Aplikasi membaca file .bat itu. Kalau menu tidak cocok, aplikasi memberi tahu dan JALANKAN tetap mati.",
                    "Choose the menu that matches how the .bat file in the package works. The app reads that .bat file. If the menu does not match, the app tells you and RUN stays off."
                ),
                13f,
                color = p.sec
            ).apply { setPadding(0, dp(4), 0, 0) }
        )
        content.addView(intro)

        content.addView(
            menuRow(
                "TP",
                tr("TANPA PILIHAN", "NO CHOICES"),
                tr(
                    "File .bat berjalan tanpa bertanya. Belum bisa dijalankan, langkahnya belum disetujui.",
                    "The .bat file runs without asking. It cannot run yet, its steps are not approved."
                )
            ) { openMenu(false) }
        )
        content.addView(
            menuRow(
                "AP",
                tr("ADA PILIHAN", "WITH CHOICES"),
                tr(
                    "File .bat bertanya wipe, root, dan reboot. Pilihannya diatur di layar menu ini.",
                    "The .bat file asks about wipe, root, and reboot. You set those on the menu screen."
                )
            ) { openMenu(true) }
        )

        val note = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(p.warnBg, 12, null)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = lp(top = 10)
        }
        note.addView(textLine(tr("catatan:", "note:"), 13f, medium = true, color = p.warnText))
        note.addView(
            textLine(
                tr(
                    "Menu ADA PILIHAN bisa dijalankan kalau file .bat-nya DragonX malachite dan cocok. Menu TANPA PILIHAN belum bisa, karena langkahnya belum disetujui.",
                    "The WITH CHOICES menu can run if its .bat file is DragonX malachite and matches. The NO CHOICES menu cannot run yet, because its steps are not approved."
                ),
                12f,
                color = p.warnText
            ).apply { setPadding(0, dp(5), 0, 0) }
        )
        content.addView(note)

        setContentView(page(ScrollView(this).apply { addView(content) }, null))
    }
}
