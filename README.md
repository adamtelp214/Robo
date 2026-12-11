# Robo - AI Assistant (Fabric, Minecraft Java 1.21.1)

Build: JDK 21 -> `gradle wrapper` -> `gradlew build` -> build/libs/robo-1.0.0.jar (put in mods with Fabric API).
Test directly: `gradlew runClient`.

API key: env var ANTHROPIC_API_KEY, or config/robo.txt (line 1 = key, optional line 2 = model name).

## Getting Robo
- Craft a Robo Core (shaped): iron ingots all around, diamond in the middle, redstone bottom-center. Right-click to build Robo.
- Or /robo summon

## Commands
/robo summon | dismiss | come | mode <follow|stay|guard|collect|mine> | torches <on|off> | scan | death | help
Or chat: "Robo, ..." (Robo can change its own mode when you ask).

## Features
Follow/teleport, guard (fights hostiles, skips creepers), collect items, laser-mine ores (drops go to you),
auto torches in dark places (uses your torches), auto-feeds you when hungry, emergency Regeneration when low,
ore radar + death-location memory shared with the AI, night/mob/hunger warnings, self-repair, repair with iron ingot.
