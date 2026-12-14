package com.hana.asistente

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Administrador de dispositivo con UN solo poder: bloquear la pantalla.
 * Para desinstalar Hana, primero se desactiva en Ajustes de Hana (o en Ajustes del celular → Administradores).
 */
class HanaAdmin : DeviceAdminReceiver() {
    companion object {
        fun component(ctx: Context) = ComponentName(ctx, HanaAdmin::class.java)

        fun isEnabled(ctx: Context): Boolean =
            ctx.getSystemService(DevicePolicyManager::class.java).isAdminActive(component(ctx))

        fun lock(ctx: Context): Boolean = try {
            if (isEnabled(ctx)) {
                ctx.getSystemService(DevicePolicyManager::class.java).lockNow()
                true
            } else false
        } catch (e: Exception) {
            false
        }

        fun requestIntent(ctx: Context): Intent =
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(ctx))
                .putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Nova solo usará este permiso para bloquear la pantalla cuando se lo pidas por voz."
                )

        fun disable(ctx: Context) {
            try { ctx.getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(component(ctx)) } catch (e: Exception) { }
        }
    }
}
