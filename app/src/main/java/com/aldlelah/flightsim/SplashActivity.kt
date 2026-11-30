package com.aldlelah.flightsim

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity

/**
 * A short branded splash screen shown before the map/flight UI loads, instead of opening
 * straight into MainActivity. Deliberately dependency-free (no androidx.core splashscreen
 * library) to avoid adding a new Gradle dependency for something this simple — just a themed
 * layout shown for a fixed delay, then handing off to MainActivity.
 */
class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }, 1200L)
    }
}
