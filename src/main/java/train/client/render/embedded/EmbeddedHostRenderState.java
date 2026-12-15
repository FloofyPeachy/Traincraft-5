package train.client.render.embedded;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.FloatBuffer;

/**
 * Manages GL state and tessellator batches for embedded-host rendering.
 * Call {@link #restore()} from a {@code finally} block after rendering.
 */
@SideOnly(Side.CLIENT)
public final class EmbeddedHostRenderState
{
	/*
	 * Minecraft 1.7.10 grows Tessellator's int buffer when a batch exceeds
	 * 2,047 quads, then replaces that large buffer with its small default after
	 * draw(). Staying slightly below that boundary prevents the same multi-MiB
	 * arrays from being allocated again for every large embedded track frame.
	 */
	private static final int MAX_QUADS_PER_BATCH = 2000;
	private static final int GL_QUERY_BUFFER_FLOATS = 16;
	private final boolean lightingEnabled;
	private final boolean cullFaceEnabled;
	private final int shadeModel;
	private final int activeTexture;
	private final int blockTextureBinding;
	private final float red;
	private final float green;
	private final float blue;
	private final float alpha;
	private boolean drawing;
	private Tessellator tessellator;
	private int quadsInBatch;

	/** Captures the OpenGL state that embedded-host rendering temporarily changes. */
	private EmbeddedHostRenderState()
	{
		lightingEnabled = GL11.glIsEnabled(GL11.GL_LIGHTING);
		cullFaceEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
		shadeModel = GL11.glGetInteger(GL11.GL_SHADE_MODEL);
		activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
		blockTextureBinding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		OpenGlHelper.setActiveTexture(activeTexture);
		// LWJGL 2 validates glGetFloat buffers against the largest possible
		// result (a 4x4 matrix), even for four-component values such as color.
		FloatBuffer colour = BufferUtils.createFloatBuffer(GL_QUERY_BUFFER_FLOATS);
		GL11.glGetFloat(GL11.GL_CURRENT_COLOR, colour);
		red = colour.get(0);
		green = colour.get(1);
		blue = colour.get(2);
		alpha = colour.get(3);
	}

	/**
	 * Captures render state and opens an embedded-host tessellator batch.
	 *
	 * @return active render-state owner
	 */
	public static EmbeddedHostRenderState begin()
	{
		return begin(true);
	}

	/**
	 * Prepares GL state for display-list compilation or replay without opening a batch.
	 *
	 * @return active display-list render-state owner
	 */
	public static EmbeddedHostRenderState beginDisplayList()
	{
		return begin(false);
	}

	/**
	 * Captures render state and optionally opens a tessellator batch.
	 *
	 * @param startTessellator whether to begin drawing quads immediately
	 * @return active render-state owner
	 */
	private static EmbeddedHostRenderState begin(boolean startTessellator)
	{
		EmbeddedHostRenderState state = new EmbeddedHostRenderState();
		boolean started = false;
		try
		{
			OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
			Minecraft.getMinecraft().renderEngine.bindTexture(TextureMap.locationBlocksTexture);
			GL11.glDisable(GL11.GL_LIGHTING);
			GL11.glDisable(GL11.GL_CULL_FACE);
			GL11.glShadeModel(GL11.GL_SMOOTH);
			if (startTessellator)
			{
				state.startDrawing();
			}
			started = true;
			return state;
		}
		finally
		{
			if (started == false)
			{
				state.restore();
			}
		}
	}

	/**
	 * Returns the retained tessellator; a non-null result does not mean a batch is open.
	 *
	 * @return retained tessellator, or {@code null} before the first tessellator lookup
	 */
	public Tessellator getTessellator()
	{
		return tessellator;
	}

	/**
	 * Opens a batch on the current tessellator and retains it through completion.
	 *
	 * @throws IllegalStateException if this state already owns an unfinished batch,
	 *         or the selected tessellator is already drawing
	 */
	public void startDrawing()
	{
		if (drawing)
		{
			throw new IllegalStateException("Embedded host batch already open");
		}
		// Angelica may replace the shared instance when a display list begins.
		tessellator = Tessellator.instance;
		tessellator.startDrawingQuads();
		drawing = true;
		quadsInBatch = 0;
	}

	/**
	 * Reserves one quad, flushing at the batch limit to avoid buffer growth.
	 * Call once before emitting each quad.
	 *
	 * @throws IllegalStateException when this state does not own an active tessellator batch
	 */
	public void prepareForQuad()
	{
		if (drawing == false)
		{
			throw new IllegalStateException("Embedded host render state is not drawing");
		}
		if (quadsInBatch >= MAX_QUADS_PER_BATCH)
		{
			drawing = false;
			tessellator.draw();
			tessellator.startDrawingQuads();
			drawing = true;
			quadsInBatch = 0;
		}
		quadsInBatch++;
	}

	/** Draws any open batch without restoring GL state. */
	public void finish()
	{
		if (drawing)
		{
			try
			{
				tessellator.draw();
			}
			finally
			{
				drawing = false;
			}
		}
	}

	/** Finishes any open batch, then restores the captured GL state. */
	public void restore()
	{
		if (drawing)
		{
			try
			{
				tessellator.draw();
			}
			finally
			{
				drawing = false;
			}
		}
		OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, blockTextureBinding);
		OpenGlHelper.setActiveTexture(activeTexture);
		GL11.glColor4f(red, green, blue, alpha);
		GL11.glShadeModel(shadeModel);
		setEnabled(GL11.GL_CULL_FACE, cullFaceEnabled);
		setEnabled(GL11.GL_LIGHTING, lightingEnabled);
	}

	/**
	 * Restores one OpenGL capability to a captured enabled state.
	 *
	 * @param capability OpenGL capability constant
	 * @param enabled whether the capability should be enabled
	 */
	private static void setEnabled(int capability, boolean enabled)
	{
		if (enabled)
		{
			GL11.glEnable(capability);
		}
		else
		{
			GL11.glDisable(capability);
		}
	}
}
