package cn.cen.willsontodo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * 设备级非对称身份密钥：Android Keystore 生成不可导出的 EC P-256 密钥对。
 * 非敏感元信息（deviceId / name / fingerprint）存 SharedPreferences。
 */
object DeviceKey {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "willson_device_key"
    private const val PREFS = "device_identity"
    private const val PREF_DEVICE_ID = "device_id"
    private const val PREF_DEVICE_NAME = "device_name"
    private const val PREF_FINGERPRINT = "fingerprint"

    @Synchronized
    fun getOrCreate(): KeyPair {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val entry = ks.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) {
            return KeyPair(entry.certificate.publicKey, entry.privateKey)
        }
        // 优先 StrongBox 安全芯片（Pixel Titan M2），不支持时回落 TEE；私钥均不可导出。
        // 注意：故意不设 setUserAuthenticationRequired(true)。该属性在密钥生成时
        // 固化、无法给已登记的现有密钥补加，改 spec 必须换新 alias 并重新登记
        // 设备（旧登记随之失效）；且它会让所有签名路径（deviceLogin 后台重登、
        // approve 批准、redeem）每次都弹系统认证。取舍：密钥 spec 保持不变，
        // 高危的 redeem 路径在 App 层加「确认弹窗 + BiometricPrompt」做门
        // （见 MainActivity.authenticateUser），现有登记不受影响。
        // 若将来要硬件级强制：新 alias（如 willson_device_key_v2）生成带
        // setUserAuthenticationRequired(true) 的密钥 → 重新登记 → 服务端吊销旧设备。
        fun buildSpec(strongBox: Boolean) = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .apply { if (strongBox && android.os.Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
            .build()
        return try {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
            kpg.initialize(buildSpec(true))
            kpg.generateKeyPair()
        } catch (e: Exception) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
            kpg.initialize(buildSpec(false))
            kpg.generateKeyPair()
        }
    }

    /** 导出 X.509 SPKI DER 公钥的 Base64 编码。 */
    fun publicKeySpkiBase64(): String {
        val spki = getOrCreate().public.encoded
        return Base64.encodeToString(spki, Base64.NO_WRAP)
    }

    /** 使用设备私钥做 ECDSA P-256 + SHA256 签名，返回 ASN.1 DER 的 Base64 编码。 */
    fun sign(message: String): String {
        val privateKey = getOrCreate().private
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey)
        sig.update(message.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    fun deviceId(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_DEVICE_ID, null)

    fun deviceName(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_DEVICE_NAME, null)

    fun fingerprint(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_FINGERPRINT, null)

    fun saveDevice(context: Context, deviceId: String, name: String, fingerprint: String? = null) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putString(PREF_DEVICE_ID, deviceId)
            putString(PREF_DEVICE_NAME, name)
            if (fingerprint != null) putString(PREF_FINGERPRINT, fingerprint)
            apply()
        }
    }

    fun clearDevice(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
