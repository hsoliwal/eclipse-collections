/*
 * Copyright (c) 2026 Hitesh Soliwal and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * and Eclipse Distribution License v. 1.0 which accompany this distribution.
 * The Eclipse Public License is available at http://www.eclipse.org/legal/epl-v10.html
 * and the Eclipse Distribution License is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 */

package org.eclipse.collections.codegenerator;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class EclipseCollectionsCodeGeneratorTest
{
    @Test
    void functionTemplatesOwnEachOutputOnce(@TempDir Path directory) throws IOException
    {
        List<URL> roots = new ArrayList<>();
        for (String name : List.of(
                "primitivePrimitiveToPrimitiveFunction1.stg",
                "primitivePrimitive2ToPrimitive2Function.stg",
                "objectPrimitiveIntToObjectFunction.stg",
                "objectPrimitivePrimitiveToObjectFunction.stg"))
        {
            Path root = Files.createDirectory(directory.resolve("api" + roots.size()));
            try (InputStream template = this.getClass().getResourceAsStream("/api/block/function/" + name))
            {
                assertNotNull(template);
                Files.copy(template, root.resolve(name));
            }
            roots.add(root.toUri().toURL());
        }

        Path generated = directory.resolve("target/generated-sources/java");
        // Two 8 x 8 grids overlap on their diagonal. The indexed functions share one column with the third grid.
        assertEquals(184, generate(roots, generated));
        assertEquals(0, generate(roots, generated));
        Collections.reverse(roots);
        assertEquals(0, generate(roots, generated));

        Path functions = generated.resolve("org/eclipse/collections/api/block/function/primitive");
        try (var files = Files.list(functions))
        {
            assertEquals(184L, files.filter(file -> file.toString().endsWith(".java")).count());
        }
        assertTrue(Files.readString(functions.resolve("ObjectLongIntToObjectFunction.java")).contains("@since 3.2."));
        assertTrue(Files.readString(functions.resolve("LongLongToLongFunction.java")).contains("LongBinaryOperator"));
    }

    private static int generate(List<URL> roots, Path generated)
    {
        return new EclipseCollectionsCodeGenerator("api", roots, message -> fail(message), generated.toFile(), ".java")
                .generateFiles();
    }
}
