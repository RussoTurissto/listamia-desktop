package com.listamia.app.ui
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.listamia.app.data.DiaryStore
@Composable internal fun DeviceSettingsDialog(store:DiaryStore,height:Dp,onClose:()->Unit) {
    AlertDialog(onDismissRequest=onClose,title={Text("Устройства")},text={Text("Раздел находится в разработке в этой промежуточной сборке.")},confirmButton={TextButton(onClick=onClose){Text("Закрыть")}})
}
