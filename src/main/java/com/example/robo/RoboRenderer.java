package com.example.robo;

import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.util.Identifier;

/** Reuses the vanilla humanoid (player) model with a custom robot texture. */
public class RoboRenderer extends BipedEntityRenderer<RoboEntity, BipedEntityModel<RoboEntity>> {
    private static final Identifier TEXTURE = Identifier.of("robo", "textures/entity/robo.png");

    public RoboRenderer(EntityRendererFactory.Context ctx) {
        super(ctx, new BipedEntityModel<>(ctx.getPart(EntityModelLayers.PLAYER)), 0.5f);
    }

    @Override
    public Identifier getTexture(RoboEntity entity) { return TEXTURE; }
}
