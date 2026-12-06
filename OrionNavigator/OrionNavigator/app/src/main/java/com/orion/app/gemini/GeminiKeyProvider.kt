package com.orion.app.gemini

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.orion.app.BuildConfig

object GeminiKeyProvider {
    private const val TAG = "GeminiKeyProvider"
    private const val PREFS_NAME = "orion_gemini_config"
    private const val KEY_PREF = "gemini_api_key"
    private const val DATABASE_URL =
        "https://orion-live-location-default-rtdb.asia-southeast1.firebasedatabase.app"

    @Volatile
    private var cachedKey: String = BuildConfig.GEMINI_API_KEY

    @Volatile
    private var initialized = false

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true

            val appContext = context.applicationContext
            val sharedPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sharedPrefs

            val savedKey = sharedPrefs.getString(KEY_PREF, null)?.trim()
            if (!savedKey.isNullOrEmpty()) {
                cachedKey = savedKey
            }

            try {
                val ref = FirebaseDatabase.getInstance(DATABASE_URL)
                    .getReference("app_config")
                    .child("gemini_api_key")

                ref.addValueEventListener(object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val remoteKey = snapshot.getValue(String::class.java)?.trim()
                        if (!remoteKey.isNullOrEmpty() && remoteKey != cachedKey) {
                            cachedKey = remoteKey
                            sharedPrefs.edit().putString(KEY_PREF, remoteKey).apply()
                            Log.d(TAG, "Updated Gemini API key from Firebase")
                        }
                    }

                    override fun onCancelled(error: DatabaseError) {
                        Log.w(TAG, "Failed to sync Gemini API key: ${error.message}")
                    }
                })
            } catch (e: Exception) {
                Log.w(TAG, "Firebase key listener setup failed: ${e.message}")
            }
        }
    }

    fun getApiKey(): String = cachedKey

    fun isConfigured(): Boolean = cachedKey.isNotBlank()
}
