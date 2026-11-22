plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace="com.example.pdfmanager"
 compileSdk=35
 defaultConfig { applicationId="com.example.pdfmanager"; minSdk=26; targetSdk=35; versionCode=6; versionName="0.6.0" }

 signingConfigs {
  create("stable") {
   val ks = System.getenv("PDFBOT_KEYSTORE_PATH")
   val storePass = System.getenv("PDFBOT_KEYSTORE_PASSWORD")
   val keyAliasValue = System.getenv("PDFBOT_KEY_ALIAS")
   val keyPass = System.getenv("PDFBOT_KEY_PASSWORD")
   if (!ks.isNullOrBlank() && !storePass.isNullOrBlank() && !keyAliasValue.isNullOrBlank() && !keyPass.isNullOrBlank()) {
    storeFile = file(ks)
    storePassword = storePass
    keyAlias = keyAliasValue
    keyPassword = keyPass
   }
  }
 }
 buildTypes {
  getByName("debug") {
   val ks = System.getenv("PDFBOT_KEYSTORE_PATH")
   if (!ks.isNullOrBlank()) signingConfig = signingConfigs.getByName("stable")
  }
 }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget="17" }
}
dependencies { implementation("androidx.documentfile:documentfile:1.0.1") }