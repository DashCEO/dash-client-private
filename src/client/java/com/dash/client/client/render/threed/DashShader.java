package com.dash.client.client.render.threed;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL33C;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** A linked OpenGL shader program with cached uniform locations. */
public final class DashShader implements AutoCloseable {
    private final Map<String, Integer> uniforms = new HashMap<>();
    private int program;

    private DashShader(int program) {
        this.program = program;
    }

    public static DashShader load(String vertexResource, String fragmentResource) {
        RenderSystem.assertOnRenderThread();
        int vertex = compile(GL33C.GL_VERTEX_SHADER, vertexResource);
        int fragment = 0;
        int program = 0;
        boolean linked = false;
        try {
            fragment = compile(GL33C.GL_FRAGMENT_SHADER, fragmentResource);
            program = GL33C.glCreateProgram();
            GL33C.glAttachShader(program, vertex);
            GL33C.glAttachShader(program, fragment);
            GL33C.glLinkProgram(program);
            if (GL33C.glGetProgrami(program, GL33C.GL_LINK_STATUS) != GL33C.GL_TRUE) {
                throw new IllegalStateException("Could not link " + vertexResource + " with " + fragmentResource
                        + ": " + GL33C.glGetProgramInfoLog(program));
            }
            linked = true;
            return new DashShader(program);
        } finally {
            if (linked) {
                GL33C.glDetachShader(program, vertex);
                GL33C.glDetachShader(program, fragment);
            } else if (program != 0) {
                GL33C.glDeleteProgram(program);
            }
            GL33C.glDeleteShader(vertex);
            if (fragment != 0) {
                GL33C.glDeleteShader(fragment);
            }
        }
    }

    private static int compile(int type, String resource) {
        final String source;
        try (InputStream input = DashShader.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Shader resource was not found");
            }
            source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException("Could not read shader " + resource, error);
        }
        int shader = GL33C.glCreateShader(type);
        GL33C.glShaderSource(shader, source);
        GL33C.glCompileShader(shader);
        if (GL33C.glGetShaderi(shader, GL33C.GL_COMPILE_STATUS) == GL33C.GL_TRUE) {
            return shader;
        }
        String log = GL33C.glGetShaderInfoLog(shader);
        GL33C.glDeleteShader(shader);
        throw new IllegalStateException("Could not compile shader " + resource + ": " + log);
    }

    public void bind() {
        GL33C.glUseProgram(program);
    }

    public int uniform(String name) {
        return uniforms.computeIfAbsent(name, key -> GL33C.glGetUniformLocation(program, key));
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (program != 0) {
            GL33C.glDeleteProgram(program);
            program = 0;
            uniforms.clear();
        }
    }
}
