package com.radr.app

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
class MainActivity : AppCompatActivity() {
    fun sendDataToWatch(context: Context) {
        val dataClient = Wearable.getDataClient(context)

        // Create a path identifier (like a URL path)
        val putDataReq = PutDataMapRequest.create("/my_path/user_info").run {
            dataMap.putString("user_name", "John Doe")
            dataMap.putLong("timestamp", System.currentTimeMillis())
            asPutDataRequest()
        }

        // "setUrgent" enables faster sync (use sparingly to save battery)
        putDataReq.setUrgent()

        val putTask = dataClient.putDataItem(putDataReq)

        putTask.addOnSuccessListener {
            Log.d("PhoneApp", "Data sent successfully")
        }
    }

     fun handleButtonClick(view: View){
         Log.d("PhoneApp", "Sending")
         sendDataToWatch(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }
}