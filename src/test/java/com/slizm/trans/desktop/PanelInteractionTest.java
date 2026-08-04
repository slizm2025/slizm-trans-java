package com.slizm.trans.desktop;

import javafx.scene.Group;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PanelInteractionTest {

    @Test
    void draggedPositionPreservesPointerOffsetAndClampsToVisibleBounds() {
        assertEquals(240.0, Panel.draggedPosition(300, 60, 8, 700));
        assertEquals(8.0, Panel.draggedPosition(-100, 60, 8, 700));
        assertEquals(700.0, Panel.draggedPosition(900, 60, 8, 700));
    }

    @Test
    void clampHandlesValuesOutsideAndInvertedBounds() {
        assertEquals(10.0, Panel.clamp(-1, 10, 100));
        assertEquals(100.0, Panel.clamp(101, 10, 100));
        assertEquals(10.0, Panel.clamp(50, 10, 5));
    }

    @Test
    void descendantsOfInteractiveControlsAreExcludedFromDrag() {
        Rectangle copy = new Rectangle(20, 20);
        Group graphic = new Group(copy);

        assertTrue(Panel.isInteractiveTarget(copy, copy));
        assertTrue(Panel.isInteractiveTarget(copy, graphic));
        assertFalse(Panel.isInteractiveTarget(new Group(), copy));
    }
}
