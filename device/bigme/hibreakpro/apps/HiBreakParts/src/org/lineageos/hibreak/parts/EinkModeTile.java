/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.content.ContentResolver;
import android.provider.Settings;
import android.service.quicksettings.Tile;

/** Reading on or off: switches the global e-ink profile between Default and Reading. */
public class EinkModeTile extends SettingsObserverTile {

    public EinkModeTile() {
        super(Settings.System.getUriFor(Keys.EINK_PROFILE));
    }

    @Override
    public void onClick() {
        ContentResolver cr = deviceResolver();
        Eink.setProfile(cr, Eink.getProfile(cr) == Eink.PROFILE_READING
                ? Eink.PROFILE_DEFAULT : Eink.PROFILE_READING);
        refresh();
    }

    @Override
    protected void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean reading = Eink.getProfile(deviceResolver()) == Eink.PROFILE_READING;
        tile.setState(reading ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(null);
        tile.updateTile();
    }
}
