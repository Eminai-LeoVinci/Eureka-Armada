package org.valkyrienskies.eureka.fabric.client

import net.fabricmc.api.EnvType
import net.fabricmc.api.Environment
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaConfigLoader
import org.valkyrienskies.eureka.fabric.PathNetworkingFabric
import org.valkyrienskies.eureka.path.ClientPathState
import org.valkyrienskies.eureka.path.PathMessages
import org.valkyrienskies.eureka.radial.RadialMenus

/**
 * The Routes wheel's two options that are the client's own (N21, the user's design of 12-07): the Routes List at the
 * top, and the show/hide toggle at the bottom. What is drawn and what is hidden lives on this side, so these are
 * labelled and run here rather than picked back to the server like the wheel's other four.
 */
@Environment(EnvType.CLIENT)
object RouteWheel {

    /** What the show/hide option would do right now, which is also what it reads. */
    private enum class Visibility(val label: String) { HIDE_ALL("Hide All"), SHOW_ROUTE("Show Route"), SHOW_ALL("Show All") }

    /**
     * As the user confirmed it: Hide All while any route line is drawn; while none is, Show Route when this player's
     * ship is following or playing a route (just that one comes back), and Show All otherwise.
     */
    private fun visibility(): Visibility = when {
        ClientPathState.anyVisible() -> Visibility.HIDE_ALL
        ClientPathState.localRouteId != 0L -> Visibility.SHOW_ROUTE
        else -> Visibility.SHOW_ALL
    }

    /** The label drawn for option [option] of a [kind] wheel, whose server-sent label is [sent]. */
    fun label(kind: Int, option: Int, sent: String): String =
        if (kind == RadialMenus.ROUTES && option == RadialMenus.ROUTE_VISIBILITY) visibility().label else sent

    /** One of the client's own options was picked. The wheel has already closed. */
    fun pick(kind: Int, option: Int) {
        if (kind != RadialMenus.ROUTES) return
        when (option) {
            RadialMenus.ROUTE_LIST -> Minecraft.getInstance().setScreen(RoutesScreen())
            RadialMenus.ROUTE_VISIBILITY -> toggleVisibility()
        }
    }

    private fun toggleVisibility() {
        val message = when (visibility()) {
            Visibility.HIDE_ALL -> {
                ClientPathState.hideEverything()
                "All routes hidden"
            }
            Visibility.SHOW_ROUTE -> {
                val id = ClientPathState.localRouteId
                // Un-hidden, not pinned: her ship flying it is what draws it, as with SHIFT+H.
                ClientPathState.hiddenRoutes.remove(id)
                "Showing '${ClientPathState.routes[id]?.name ?: "this route"}'"
            }
            Visibility.SHOW_ALL -> {
                ClientPathState.showEverything()
                // Pull the current set in case a route was recorded while we weren't looking, as SHIFT+H does.
                PathNetworkingFabric.sendAction(PathNetworkingFabric.ACTION_REQUEST_ROUTES)
                "Showing ${ClientPathState.routes.size} route(s)"
            }
        }
        EurekaConfig.CLIENT.showAllPaths = ClientPathState.showAll
        EurekaConfigLoader.save()
        PathHud.add(Component.literal(message), SHOW_ARGB, PathMessages.Topic.ROUTES_VISIBILITY)
    }

    private const val SHOW_ARGB = 0xFF9BE38A.toInt()
}
