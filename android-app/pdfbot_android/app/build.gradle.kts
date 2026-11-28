plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val pdfbotKeystorePath = providers.environmentVariable("PDFBOT_KEYSTORE_PATH").orNull
val pdfbotStorePassword = providers.environmentVariable("PDFBOT_KEYSTORE_PASSWORD").orNull
val pdfbotKeyAlias = providers.environmentVariable("PDFBOT_KEY_ALIAS").orNull
val pdfbotKeyPassword = providers.environmentVariable("PDFBOT_KEY_PASSWORD").orNull
val pdfbotSigningReady = !pdfbotKeystorePath.isNullOrBlank() &&
    !pdfbotStorePassword.isNullOrBlank() &&
    !pdfbotKeyAlias.isNullOrBlank() &&
    !pdfbotKeyPassword.isNullOrBlank()

android {
 namespace="com.example.pdfmanager"
 compileSdk=35
 defaultConfig { applicationId="com.example.pdfmanager"; minSdk=26; targetSdk=35; versionCode=6; versionName="0.6.0" }

 signingConfigs {
  create("stable") {
   if (pdfbotSigningReady) {
    storeFile = java.io.File(pdfbotKeystorePath!!)
    storePassword = pdfbotStorePassword!!
    keyAlias = pdfbotKeyAlias!!
    keyPassword = pdfbotKeyPassword!!
   }
  }
 }
 buildTypes {
  getByName("debug") {
   if (pdfbotSigningReady) signingConfig = signingConfigs.getByName("stable")
  }
 }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget="17" }
}
dependencies { implementation("androidx.documentfile:documentfile:1.0.1") }
