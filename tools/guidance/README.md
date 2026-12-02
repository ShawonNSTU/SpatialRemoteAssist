# 3D repair guidance pipeline

Generates the animated AR guidance the app plays with Filament
(`app/src/main/assets/guidance/`), from the same procedures the app shows.

1. `./gradlew :core:test --tests '*GuidanceExportTest*'` writes `procedures.json` from
   `RepairProcedures` (every step and its exact movements).
2. `python build_guidance.py -- procedures.json ../../app/src/main/assets/guidance`
   (Blender as a Python module: `pip install bpy`) builds the Samsung POWERbot VR7000 with separate
   moving parts, see-through "ghost" copies, a realistic skinned right hand and effects, animates
   every step of every procedure from its movements, and exports `vr7000_guide.glb` (one animation)
   and `guide_index.json` (where each step's clip starts and ends).
3. `python review.py -- <guide dir> clean-filter video <frames dir>` renders a procedure back from
   the exported file, to check it.

`GuidanceAssetTest` (app) fails if the procedures change without regenerating the asset.

The hand model is the WebXR generic hand (MIT, Amazon; `assets/generic-hand-LICENSE.md`).
