package com.example.pocketcloudappforsharing

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.example.pocketcloudappforsharing.databinding.ActivityMainBinding
import android.view.animation.AlphaAnimation
import android.view.animation.DecelerateInterpolator

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        // Subtle fade animation for title
        val fade = AlphaAnimation(0f, 1f).apply {
            duration = 600
            interpolator = DecelerateInterpolator()
        }
        binding.textTitle.startAnimation(fade)

        binding.btnHost.setOnClickListener {
            startActivity(Intent(this, HostActivity::class.java))
        }

        binding.btnClient.setOnClickListener {
            startActivity(Intent(this, ClientActivity::class.java))
        }
    }
}