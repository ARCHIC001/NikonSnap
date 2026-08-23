package dev.nikonsnap

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.nikonsnap.ui.AppRoot
import dev.nikonsnap.ui.MainViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as NikonsnapApp
        setContent {
            val viewModel: MainViewModel = viewModel(factory = MainViewModel.Factory(app))
            AppRoot(viewModel)
        }
    }
}
