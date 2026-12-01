package io.github.bingkkni.dirtyshoe;

import net.minecraft.nbt.*;
import java.lang.reflect.Method;
import org.junit.Test;
import static org.junit.Assert.*;

public class NbtCanonicalTest {
    private static String canonical(INBT value) throws Exception {
        Method method = ArmorIdentity.class.getDeclaredMethod("canonical", INBT.class);
        method.setAccessible(true); return (String) method.invoke(null, value);
    }
    @Test public void nestedKeysAndInsertionOrderAreStable() throws Exception {
        CompoundNBT a = new CompoundNBT(), b = new CompoundNBT();
        CompoundNBT x = new CompoundNBT(), y = new CompoundNBT();
        x.putInt("z", 1); x.putInt("a", 2); y.putInt("a", 2); y.putInt("z", 1);
        a.put("nested", x); a.putInt("first", 9);
        b.putInt("first", 9); b.put("nested", y);
        assertEquals(canonical(a), canonical(b));
        y.putInt("z", 3); assertNotEquals(canonical(a), canonical(b));
    }
    @Test public void equalLengthArraysDoNotCollide() throws Exception {
        CompoundNBT a = new CompoundNBT(), b = new CompoundNBT();
        a.putByteArray("data", new byte[] {1, 2, 3}); b.putByteArray("data", new byte[] {1, 2, 4});
        assertNotEquals(canonical(a), canonical(b));
    }
}
