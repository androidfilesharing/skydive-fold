package com.skydive.fold.core.device

import java.util.Locale

/**
 * Legitimate privacy & safety detector for Indonesian and global m-Banking, digital bank,
 * e-wallet, and financial apps.
 *
 * Used strictly to respect banking security policies:
 * 1. Automatically hides Skydive's floating Orb & pauses mic/Live whenever a banking app is active
 *    so the overlay never obscures banking buttons or listens during financial transactions.
 * 2. Paired with the official 1-tap "Mode m-Banking" (AccessibilityService.disableSelf()) for banks
 *    that require all third-party Accessibility Services to be disabled during transactions.
 */
object BankingAppDetector {

    private val knownFinancialPackages = setOf(
        // Major Indonesian Banks
        "com.bca",                              // BCA Mobile
        "com.bca.mybca.omni.android",           // myBCA
        "com.bcadigital.blu",                   // blu by BCA Digital
        "id.bmri.livin",                        // Livin' by Mandiri
        "com.bankmandiri.mandirionline",        // Mandiri Online (legacy)
        "id.co.bri.brimo",                      // BRImo
        "bri.delivery.brimobile",               // BRI Mobile (legacy)
        "src.com.bni",                          // BNI Mobile Banking
        "id.bni.wondr",                         // wondr by BNI
        "com.bni.wondr",                        // wondr by BNI (alt)
        "com.bsm.activity2",                    // BSI Mobile
        "id.co.bankbsi.byond",                  // BYOND by BSI
        "com.bsi.mobile",                       // BSI Mobile (alt)
        "id.co.btn.mobilebanking.android",      // BTN Mobile / bale
        "id.co.cimbniaga.mobile.android",       // OCTO Mobile CIMB Niaga
        "com.cimbniaga.octo",                   // OCTO Mobile (alt)
        "com.ocbcnisp.onemobile",               // OCBC mobile
        "net.myinfosys.PermataMobileX",         // Permata ME
        "id.co.danamon.dbank",                  // D-Bank PRO Danamon
        "com.panin.mobile",                     // MobilePanin
        "id.com.uiux.mobile",                   // M2U ID Maybank
        "com.bankmega.msmiledev",               // M-Smile Bank Mega
        "com.uob.id.digitalbank",               // UOB TMRW Indonesia
        "com.dbs.id.digitalbank",               // digibank by DBS
        "com.hsbc.hsbcindonesia",               // HSBC Indonesia
        "com.banksinarmas.simobi",              // SimobiPlus
        "com.bjb.digi",                         // DIGI bank bjb
        "id.co.bankdki.jakone.mbanking",        // JakOne Mobile
        // Indonesian Digital Banks
        "id.co.bankbkemobile.digitalbank",      // SeaBank
        "com.jago.digitalBanking",              // Bank Jago
        "com.btpn.dc",                          // Jenius
        "id.superbank.app",                     // Superbank
        "id.krom.app",                          // Krom Bank
        "com.allobank.app",                     // Allo Bank
        "id.co.bankbjj.banksaqu",               // Bank Saqu
        "com.bnc.finance",                      // neobank (BNC)
        "id.hibank.mobile",                     // hibank
        // Indonesian E-Wallets & Finance / Investment
        "id.dana",                              // DANA
        "ovo.id",                               // OVO
        "com.gojek.gopay",                      // GoPay
        "com.shopeepay.id",                     // ShopeePay
        "com.telkom.mwallet",                   // LinkAja
        "id.flip",                              // Flip
        "com.bibit.bibitid",                    // Bibit
        "com.stockbit.android",                 // Stockbit
        "ajaib.co.id",                          // Ajaib
        "com.EmasDigi",                         // Pluang
        "com.paypal.android.p2pmobile",         // PayPal
        "com.samsung.android.spay"              // Samsung Wallet / Pay
    )

    private val excludedSystemPrefixes = listOf(
        "com.skydive.fold",
        "com.android.",
        "com.google.android.",
        "com.sec.android.",
        "com.samsung.android.app.",
        "com.samsung.android.honeyboard",
        "com.whatsapp",
        "com.instagram",
        "com.twitter",
        "com.ss.android"
    )

    private val financialPackageKeywords = listOf(
        "mbanking",
        "mobilebanking",
        "digitalbank",
        "ibanking",
        "internetbanking",
        "ewallet",
        "mybca",
        "brimo",
        "livin",
        "bankmandiri",
        "bankbri",
        "bankbni",
        "bankbsi",
        "cimbniaga",
        "seabank",
        "allobank",
        "superbank"
    )

    fun isBankingOrWalletApp(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        if (pkg in knownFinancialPackages) return true
        val lower = pkg.lowercase(Locale.ROOT)
        if (knownFinancialPackages.any { it.equals(pkg, ignoreCase = true) }) return true
        if (excludedSystemPrefixes.any { lower.startsWith(it) }) return false
        return financialPackageKeywords.any { lower.contains(it) }
    }
}
