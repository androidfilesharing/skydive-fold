package com.skydive.fold.core.device

import java.util.Locale

/**
 * Privacy detector for banking, brokerage, payment, and password-manager apps.
 *
 * Used to hide the floating Orb and pause capture whenever a sensitive app is active.
 * The built-in list covers major Indonesian and US institutions; users can add more
 * package names in Settings.
 */
object BankingAppDetector {

    private val knownFinancialPackages = setOf(
        // Major Indonesian Banks
        "com.bca",
        "com.bca.mybca.omni.android",
        "com.bcadigital.blu",
        "id.bmri.livin",
        "com.bankmandiri.mandirionline",
        "id.co.bri.brimo",
        "bri.delivery.brimobile",
        "src.com.bni",
        "id.bni.wondr",
        "com.bni.wondr",
        "com.bsm.activity2",
        "id.co.bankbsi.byond",
        "com.bsi.mobile",
        "id.co.btn.mobilebanking.android",
        "id.co.cimbniaga.mobile.android",
        "com.cimbniaga.octo",
        "com.ocbcnisp.onemobile",
        "net.myinfosys.PermataMobileX",
        "id.co.danamon.dbank",
        "com.panin.mobile",
        "id.com.uiux.mobile",
        "com.bankmega.msmiledev",
        "com.uob.id.digitalbank",
        "com.dbs.id.digitalbank",
        "com.hsbc.hsbcindonesia",
        "com.banksinarmas.simobi",
        "com.bjb.digi",
        "id.co.bankdki.jakone.mbanking",
        "id.co.bankbkemobile.digitalbank",
        "com.jago.digitalBanking",
        "com.btpn.dc",
        "id.superbank.app",
        "id.krom.app",
        "com.allobank.app",
        "id.co.bankbjj.banksaqu",
        "com.bnc.finance",
        "id.hibank.mobile",
        "id.dana",
        "ovo.id",
        "com.gojek.gopay",
        "com.shopeepay.id",
        "com.telkom.mwallet",
        "id.flip",
        "com.bibit.bibitid",
        "com.stockbit.android",
        "ajaib.co.id",
        "com.EmasDigi",
        // US banks, brokerages, and payment apps
        "com.chase.sig.android",
        "com.infonow.bofa",
        "com.wf.wellsfargomobile",
        "com.citi.citimobile",
        "com.konylabs.capitalone",
        "com.americanexpress.android.acctsvcs.us",
        "com.venmo",
        "com.squareup.cash",
        "com.paypal.android.p2pmobile",
        "com.fidelity.android",
        "com.schwab.mobile",
        "com.robinhood.android",
        "com.samsung.android.spay",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        // Password managers
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.keepassdroid",
        "proton.android.pass",
        "com.dashlane"
    )

    private val excludedSystemPrefixes = listOf(
        "com.skydive.fold",
        "com.android.",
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
        "superbank",
        "wellsfargo",
        "capitalone",
        "americanexpress",
        "1password",
        "bitwarden",
        "keepass",
        "dashlane"
    )

    fun isBankingOrWalletApp(packageName: String, extraPackages: Set<String> = emptySet()): Boolean =
        isSensitiveApp(packageName, extraPackages)

    fun isSensitiveApp(packageName: String, extraPackages: Set<String> = emptySet()): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        if (pkg in knownFinancialPackages) return true
        if (extraPackages.any { it.equals(pkg, ignoreCase = true) }) return true
        val lower = pkg.lowercase(Locale.ROOT)
        if (knownFinancialPackages.any { it.equals(pkg, ignoreCase = true) }) return true
        if (excludedSystemPrefixes.any { lower.startsWith(it) }) return false
        // Google Wallet / password-manager packages live under com.google.android.apps.*
        if (lower.startsWith("com.google.android.apps.wallet") ||
            lower.contains("password") ||
            lower.contains("keepass")
        ) {
            return true
        }
        if (lower.startsWith("com.google.android.")) return false
        return financialPackageKeywords.any { lower.contains(it) }
    }

    fun builtInPackages(): Set<String> = knownFinancialPackages
}
