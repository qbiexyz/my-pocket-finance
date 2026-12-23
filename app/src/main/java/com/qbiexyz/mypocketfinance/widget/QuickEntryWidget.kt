package com.qbiexyz.mypocketfinance.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.layout.*
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.R

class QuickEntryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val intent = entryIntent(context)
        provideContent {
            Box(modifier = GlanceModifier.fillMaxSize().padding(2.dp)
                .semantics { contentDescription = "快速記帳" }.clickable(actionStartActivity(intent)), contentAlignment = Alignment.Center) {
                Image(provider = ImageProvider(R.drawable.widget_circle), contentDescription = null,
                    modifier = GlanceModifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
    }
    companion object {
        fun entryIntent(context: Context): Intent = Intent(context, MainActivity::class.java).putExtra("quick_entry", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
class QuickEntryReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = QuickEntryWidget() }
