package com.dash.client.client;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.lwjgl.opengl.GL;

/** Offline render check in a hidden 3.3 core context. The left half simulates opaque terrain. */
public final class SkyProgramChecks {
    private static final int W = 960, H = 540;
    private static final int[] pixels = new int[W * H];

    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new IllegalStateException("GLFW init failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(W, H, "SkyShader test", 0, 0);
            if (window == 0) throw new IllegalStateException("OpenGL 3.3 core not available");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println("OpenGL " + glGetString(GL_VERSION));
            int vao = glGenVertexArrays();
            glBindVertexArray(vao);
            glViewport(0, 0, W, H);
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_EQUAL);
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            var hashes = new HashSet<Integer>();
            for (String id : List.of("nebula", "aurora", "stars", "plasma", "neon")) {
                int program = glCreateProgram();
                try {
                    attach(program, GL_VERTEX_SHADER, id + ".vsh");
                    attach(program, GL_FRAGMENT_SHADER, id + ".fsh");
                    glLinkProgram(program);
                    if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
                        throw new AssertionError(glGetProgramInfoLog(program));
                    glUseProgram(program);
                    glUniform2f(glGetUniformLocation(program, "uResolution"), W, H);
                    glUniform3f(glGetUniformLocation(program, "uColor"), .2F, .6F, 1F);
                    glUniform3f(glGetUniformLocation(program, "uColor1"), 1F, 0, 0);
                    glUniform3f(glGetUniformLocation(program, "uColor2"), 0, 1F, 0);
                    glUniform3f(glGetUniformLocation(program, "uColor3"), 0, 0, 1F);
                    glUniform3f(glGetUniformLocation(program, "uCamRight"), 1F, 0, 0);
                    glUniform3f(glGetUniformLocation(program, "uCamUp"), 0, .8F, .6F);
                    glUniform3f(glGetUniformLocation(program, "uCamForward"), 0, .6F, -.8F);
                    glUniform1f(glGetUniformLocation(program, "uFov"), 70);
                    glUniform1f(glGetUniformLocation(program, "uSpeed"), 1);
                    glUniform1f(glGetUniformLocation(program, "uScale"), 5);
                    glUniform1f(glGetUniformLocation(program, "uIntensity"), .01F);
                    glUniform1f(glGetUniformLocation(program, "FogEnd"), 1);
                    int full = frame(program, 1, 1), blended = frame(program, 1, .5F), later = frame(program, 3, .5F);
                    if (full == blended || blended == later || !hashes.add(full))
                        throw new AssertionError("No blend, movement or unique output in " + id);
                    System.out.println("PASS " + id + " blend, motion, far plane " + Integer.toHexString(full));
                } finally {
                    glUseProgram(0);
                    glDeleteProgram(program);
                }
            }
            glDeleteVertexArrays(vao);
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void attach(int program, int type, String path) throws IOException {
        try (var input = SkyProgramChecks.class.getResourceAsStream("/assets/dash-client/shaders/core/sky_" + path)) {
            if (input == null) throw new IOException("Missing " + path);
            int shader = glCreateShader(type);
            try {
                glShaderSource(shader, new String(input.readAllBytes(), StandardCharsets.UTF_8));
                glCompileShader(shader);
                if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
                    throw new AssertionError(path + " " + glGetShaderInfoLog(shader));
                glAttachShader(program, shader);
            } finally { glDeleteShader(shader); }
        }
    }

    private static int frame(int program, float time, float alpha) {
        glDepthMask(true);
        glClearColor(.35F, .26F, .68F, 1);
        glClearDepth(1);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, W / 2, H);
        glClearDepth(.4);
        glClear(GL_DEPTH_BUFFER_BIT);
        glDisable(GL_SCISSOR_TEST);
        glDepthMask(false);
        glUniform1f(glGetUniformLocation(program, "uTime"), time);
        glUniform1f(glGetUniformLocation(program, "uAlpha"), alpha);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        if (glGetError() != GL_NO_ERROR) throw new AssertionError("OpenGL error");
        int changes = 0;
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] == pixels[0]) continue;
            if (i % W < W / 2) throw new AssertionError("Sky drew over opaque terrain");
            changes++;
        }
        if (changes == 0) throw new AssertionError("Empty sky pass");
        return Arrays.hashCode(pixels);
    }
}
