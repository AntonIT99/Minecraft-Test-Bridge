package dev.testbridge.internal;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneTest
{
    private static Scene scene(String json)
    {
        return Scene.parse("test", JsonParser.parseString(json).getAsJsonObject());
    }

    private static CameraPath.Point point(double x, double y, double z)
    {
        return new CameraPath.Point(new double[]{x, y, z}, new double[]{0, 0, 0}, 60, 0);
    }

    @Test
    void theCameraPassesItsPointsAtASteadySpeed()
    {
        CameraPath path = new CameraPath(List.of(point(0, 0, 0), point(10, 0, 0), point(10, 0, 40)));
        assertArrayEquals(new double[]{0, 0, 0}, path.along(0).position(), 1e-6);
        assertArrayEquals(new double[]{10, 0, 40}, path.along(1).position(), 1e-6);
        double nearest = 99;
        double shortest = 99;
        double longest = 0;
        for (int step = 0; step < 200; step++)
        {
            double[] here = path.along(step / 200.0).position();
            double length = CameraPath.distance(here, path.along((step + 1) / 200.0).position());
            shortest = Math.min(shortest, length);
            longest = Math.max(longest, length);
            nearest = Math.min(nearest, CameraPath.distance(here, new double[]{10, 0, 0}));
        }
        assertTrue(nearest < 0.3, "passes " + nearest + " from the middle point");
        assertTrue(longest < 2 * shortest, shortest + " to " + longest);
    }

    @Test
    void aZoomDoesNotSlowTheCameraDown()
    {
        CameraPath path = new CameraPath(List.of(point(0, 0, 0), point(10, 0, 0), new CameraPath.Point(new double[]{20, 0, 0}, new double[]{0, 0, 0}, 30, 0)));
        assertEquals(10, path.along(0.5).position()[0], 0.01);
    }

    @Test
    void aCameraThatOnlyTurnsStillTakesItsTime()
    {
        double[] place = {1, 2, 3};
        CameraPath path = new CameraPath(List.of(new CameraPath.Point(place, new double[]{0, 0, 0}, 60, 0), new CameraPath.Point(place, new double[]{10, 0, 0}, 30, 0)));
        assertEquals(5, path.along(0.5).lookAt()[0], 0.5);
        assertEquals(45, path.along(0.5).fov(), 2);
        assertArrayEquals(place, path.along(0.7).position(), 1e-9);
    }

    @Test
    void aNewWalkBeginsWhereTheOldOneHasGotTo()
    {
        ActorTrack track = new ActorTrack(new double[]{0, 0, 0});
        assertEquals(6, track.walk(1, List.of(new double[]{10, 0, 0}), 2, 0));
        assertEquals(4, track.at(3).x(), 1e-9);
        assertTrue(track.at(3).isMoving());
        track.walk(3, List.of(new double[]{4, 0, 5}), 1, 2);
        assertEquals(4, track.at(4).x(), 1e-9);
        assertEquals(2.5, track.at(4).z(), 1e-9);
        assertFalse(track.at(5).isMoving());
        track.teleport(8, new double[]{1, 2, 3});
        assertEquals(5, track.at(7.9).z(), 1e-9);
        assertEquals(3, track.at(8).z(), 1e-9);
    }

    @Test
    void shotsLastUntilTheNextOne()
    {
        Scene scene = scene("""
            {"camera":[{"at":4,"duration":2,"look_at":"hero","path":[{"position":[5,5,5]}]},{"look_at":[0,0,0],"path":[{"position":[1,1,1]},{"position":[3,1,1]}],"ease":"linear"}],
            "actors":[{"name":"hero","entity":"minecraft:pig","position":[0,0,0],"actions":[{"at":7,"do":"say","text":"Hi","duration":3}]}]}""");
        assertEquals(10, scene.duration());
        assertEquals(2, scene.shotAt(2).at(2).position()[0], 1e-3);
        assertEquals("hero", scene.shotAt(9).target());
        assertNull(scene.shotAt(9).at(9).lookAt());
        assertEquals("hero", scene.captions().get(0).speaker());
    }

    @Test
    void openingFromBlackIsBlackBefore()
    {
        String camera = "{\"camera\":[{\"duration\":10,\"look_at\":[0,0,0],\"path\":[{\"position\":[1,1,1]}]}],\"fades\":";
        Scene scene = scene(camera + "[{\"at\":1,\"duration\":2,\"to\":\"clear\"},{\"at\":8,\"duration\":1,\"to\":\"black\"}]}");
        double[] wanted = {1, 1, 0.5, 0, 0, 0.5, 1};
        double[] times = {0, 1, 2, 3, 7, 8.5, 9.5};
        for (int index = 0; index < times.length; index++)
            assertEquals(wanted[index], scene.blackness(times[index]), 1e-9, "at " + times[index]);
        assertEquals(0, scene(camera + "[]}").blackness(3));
    }

    @Test
    void mistakesAreNamed()
    {
        String actor = "{\"camera\":[{\"duration\":3,\"look_at\":[0,0,0],\"path\":[{\"position\":[1,1,1]}]}],\"actors\":[{\"name\":\"a\",\"entity\":\"minecraft:pig\",\"position\":[0,0,0],\"actions\":[%s]}]}";
        assertTrue(assertThrows(BridgeException.class, () -> scene(actor.formatted("{\"at\":1,\"do\":\"look\",\"to\":\"b\"}"))).getMessage().contains("called b"));
        assertTrue(assertThrows(BridgeException.class, () -> scene(actor.formatted("{\"at\":1,\"do\":\"dance\"}"))).getMessage().contains("dance"));
        assertThrows(BridgeException.class, () -> scene("{\"camera\":[]}"));
        assertTrue(assertThrows(BridgeException.class, () -> scene("{\"kamera\":[]}")).getMessage().contains("kamera"));
    }
}
