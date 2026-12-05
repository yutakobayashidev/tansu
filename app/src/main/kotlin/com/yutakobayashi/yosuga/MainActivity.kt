package com.yutakobayashi.yosuga

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yutakobayashi.yosuga.ui.settings.LocalSelectedAuthMethod
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    enableEdgeToEdge()
    val selectedAuthMethod = appContainer.authMethodSelection.selectedId
    setContent {
      val authMethod by selectedAuthMethod.collectAsStateWithLifecycle()
      CompositionLocalProvider(LocalSelectedAuthMethod provides authMethod) {
        YosugaTheme { Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MainNavigation() } }
      }
    }
  }
}
