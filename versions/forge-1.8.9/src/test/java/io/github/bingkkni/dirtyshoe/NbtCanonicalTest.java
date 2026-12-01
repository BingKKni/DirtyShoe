package io.github.bingkkni.dirtyshoe;

import net.minecraft.nbt.*;
import java.lang.reflect.Method;
import org.junit.Test;
import static org.junit.Assert.*;

public class NbtCanonicalTest {
    private static String canonical(NBTBase value) throws Exception {
        Method method = ArmorIdentity.class.getDeclaredMethod("canonical", NBTBase.class);
        method.setAccessible(true); return (String) method.invoke(null, value);
    }
    @Test public void nestedKeysAndInsertionOrderAreStable() throws Exception {
        NBTTagCompound a = new NBTTagCompound(), b = new NBTTagCompound();
        NBTTagCompound x = new NBTTagCompound(), y = new NBTTagCompound();
        x.setInteger("z", 1); x.setInteger("a", 2); y.setInteger("a", 2); y.setInteger("z", 1);
        a.setTag("nested", x); a.setInteger("first", 9);
        b.setInteger("first", 9); b.setTag("nested", y);
        assertEquals(canonical(a), canonical(b));
        y.setInteger("z", 3); assertNotEquals(canonical(a), canonical(b));
    }
    @Test public void equalLengthArraysDoNotCollide() throws Exception {
        NBTTagCompound a = new NBTTagCompound(), b = new NBTTagCompound();
        a.setByteArray("data", new byte[] {1, 2, 3}); b.setByteArray("data", new byte[] {1, 2, 4});
        assertNotEquals(canonical(a), canonical(b));
    }
}
