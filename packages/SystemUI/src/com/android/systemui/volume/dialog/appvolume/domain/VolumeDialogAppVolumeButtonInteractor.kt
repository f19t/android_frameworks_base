package com.android.systemui.volume.dialog.appvolume.domain

import com.android.systemui.volume.Events
import com.android.systemui.volume.appvolume.domain.interactor.AppVolumeInteractor
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialog
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogVisibilityInteractor
import com.android.systemui.volume.dialog.settings.domain.VolumeDialogSettingsButtonInteractor
import com.android.systemui.volume.domain.interactor.VolumePanelNavigationInteractor
import com.android.systemui.volume.ui.navigation.VolumeNavigator
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Exposes [VolumeDialogAppVolumeButtonViewModel]. */
@VolumeDialogScope
class VolumeDialogAppVolumeButtonInteractor
@Inject
constructor(
    @VolumeDialog private val coroutineScope: CoroutineScope,
    private val volumeNavigator: VolumeNavigator,
    private val volumePanelNavigationInteractor: VolumePanelNavigationInteractor,
    private val visibilityInteractor: VolumeDialogVisibilityInteractor,
    appVolumeInteractor: AppVolumeInteractor,
    settingsButtonInteractor: VolumeDialogSettingsButtonInteractor,
) {
    // 有应用在播放才显示；开机引导和屏幕固定期间跟设置按钮一样隐藏。
    val isVisible: StateFlow<Boolean> =
        combine(appVolumeInteractor.activeAppVolumes, settingsButtonInteractor.isVisible) {
                apps,
                isSettingsButtonVisible ->
                isSettingsButtonVisible && apps.isNotEmpty()
            }
            .stateIn(coroutineScope, SharingStarted.Eagerly, false)

    fun onButtonClicked() {
        volumeNavigator.openVolumePanel(
            volumePanelNavigationInteractor.getAppVolumePanelRoute()
        )
        visibilityInteractor.dismissDialog(Events.DISMISS_REASON_SETTINGS_CLICKED)
    }
}
