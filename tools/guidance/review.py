"""
Renders the exported guidance asset (vr7000_guide.glb) back, to check it: imports the glb exactly
as the app gets it, plays one procedure, renders frames.

Usage: python review.py -- <guide_dir> <procedure-id> stills <out.png>
       python review.py -- <guide_dir> <procedure-id> video <frames_dir> [samples] [step_every]
"""
import bpy, json, math, os, sys
from mathutils import Vector

ARGS = sys.argv[sys.argv.index("--") + 1:]
GUIDE_DIR, PROC, MODE = ARGS[0], ARGS[1], ARGS[2]


def setup():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=os.path.join(GUIDE_DIR, "vr7000_guide.glb"))
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.use_denoising = True
    sc.render.resolution_x, sc.render.resolution_y = int(os.environ.get("REVIEW_W", 540)), int(os.environ.get("REVIEW_H", 960))
    sc.view_settings.view_transform = "AgX"
    sc.view_settings.exposure = -0.9
    # Floor and room light.
    bpy.ops.mesh.primitive_plane_add(size=8, location=(0.2, -0.2, 0))
    floor = bpy.context.active_object
    m = bpy.data.materials.new("floor"); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]; b.inputs["Base Color"].default_value = (0.56, 0.545, 0.52, 1); b.inputs["Roughness"].default_value = 0.35
    floor.data.materials.append(m)
    w = bpy.data.worlds.new("w"); sc.world = w; w.use_nodes = True
    w.node_tree.nodes["Background"].inputs["Color"].default_value = (0.78, 0.8, 0.83, 1)
    w.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.45
    for name, loc, rot, power in (("key", (-0.9, -0.6, 1.6), (0.6, -0.5, 0), 170), ("fill", (1.2, -1.0, 1.1), (0.9, 0.7, 0), 80)):
        l = bpy.data.lights.new(name, "AREA"); l.energy = power; l.size = 1.8
        o = bpy.data.objects.new(name, l); o.location = loc; o.rotation_euler = rot; sc.collection.objects.link(o)
    cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); sc.collection.objects.link(cam); sc.camera = cam
    cam.data.lens = 24; cam.data.sensor_width = 24
    cam.location = (0.42, -0.78, 0.72)
    t = bpy.data.objects.new("t", None); sc.collection.objects.link(t); t.location = (0.03, 0.0, 0.1)
    c = cam.constraints.new("TRACK_TO"); c.target = t; c.track_axis = "TRACK_NEGATIVE_Z"; c.up_axis = "UP_Y"
    # The demonstrator view shows the real parts; hide the ghosts (they are for the real robot).
    for o in bpy.data.objects:
        if o.name.startswith("ghost_"):
            o.hide_render = True
    return sc


def main():
    sc = setup()
    index = json.load(open(os.path.join(GUIDE_DIR, "guide_index.json")))
    fps = index["fps"]
    steps = index["procedures"][PROC]
    if MODE == "stills":

        paths = []
        for i, s in enumerate(steps):
            t = s["start"] + (s["end"] - s["start"]) * 0.55
            sc.frame_set(int(round(t * fps)) + 1)
            sc.cycles.samples = 10
            p = f"/tmp/review_{i}.png"
            sc.render.filepath = p
            bpy.ops.render.render(write_still=True)
            paths.append((p, s["title"]))
        json.dump(paths, open("/tmp/review_paths.json", "w"))
    else:
        out = ARGS[3]
        samples = int(ARGS[4]) if len(ARGS) > 4 else 8
        every = int(ARGS[5]) if len(ARGS) > 5 else 1
        os.makedirs(out, exist_ok=True)
        sc.cycles.samples = samples
        first = int(round(steps[0]["start"] * fps)) + 1
        last = int(round(steps[-1]["end"] * fps))
        n = 0
        for f in range(first, last + 1, every):
            path = os.path.join(out, f"f{n:05d}.png")
            n += 1
            if os.path.exists(path):
                continue
            sc.frame_set(f)
            sc.render.filepath = path
            bpy.ops.render.render(write_still=True)
            print("rendered", f, flush=True)


main()
