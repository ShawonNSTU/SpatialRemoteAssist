"""
Builds the AR repair-guidance asset for the Samsung POWERbot VR7000 from procedures.json
(exported by core's GuidanceExportTest from RepairProcedures, so the animations always match the
steps the app shows).

Output (app/src/main/assets/guidance/):
  vr7000_guide.glb   robot parts, ghost parts, a realistic skinned right hand and effects, with ONE
                     animation covering every step of every procedure back to back
  guide_index.json   where each step's clip starts and ends (seconds), per procedure

Coordinates: modelled in Blender at (x, -z, y) of the robot frame, so after glTF's Y-up conversion
the asset is exactly in the robot frame the app uses (x right, y up, z front; origin = centre of the
round back on the floor).

Node names the app relies on:
  body_*  the robot shell (shown on the 3D model beside the robot, hidden on the real robot)
  part_*  moving parts as they really look (same)
  ghost_* see-through red copies of moving parts (shown on the real robot only)
  hand_*  the hand; fx_* arrows and ripples (shown on both)

Usage: python build_guidance.py -- <procedures.json> <out_dir> [--review <procedure-id> <frames_dir> <samples>]
"""
import bpy, bmesh, json, math, os, sys
from mathutils import Vector, Euler, Matrix, Quaternion

ARGS = sys.argv[sys.argv.index("--") + 1:]
PROCS_JSON, OUT_DIR = ARGS[0], ARGS[1]
HERE = os.path.dirname(os.path.abspath(__file__))
HAND_GLB = os.environ.get("HAND_GLB", os.path.join(HERE, "assets/generic-hand-right.glb"))
FONT_BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

FPS = 24
BACK_R, FRONT, CORNER = 0.1705, 0.1785, 0.045


def R(x, y, z):
    return Vector((x, -z, y))


def RV(v):
    return R(v["x"], v["y"], v["z"])


# ------------------------------------------------------------------ materials

def principled(name, color, metallic=0.0, rough=0.5, coat=0.0, alpha=1.0, emission=None, strength=0.0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*color, 1)
    b.inputs["Metallic"].default_value = metallic
    b.inputs["Roughness"].default_value = rough
    b.inputs["Coat Weight"].default_value = coat
    b.inputs["Alpha"].default_value = alpha
    if emission:
        b.inputs["Emission Color"].default_value = (*emission, 1)
        b.inputs["Emission Strength"].default_value = strength
    if alpha < 1.0:
        try:
            m.surface_render_method = "BLENDED"
        except Exception:
            pass
    return m


MAT = {}


def materials():
    MAT["titanium"] = principled("titanium", (0.70, 0.72, 0.74), metallic=1.0, rough=0.28)
    MAT["lid"] = principled("lid", (0.012, 0.013, 0.015), rough=0.07, coat=1.0)
    MAT["skirt"] = principled("skirt", (0.035, 0.037, 0.04), rough=0.55)
    MAT["rubber"] = principled("rubber", (0.02, 0.02, 0.022), rough=0.8)
    MAT["bin"] = principled("bin", (0.11, 0.115, 0.125), rough=0.06, coat=1.0)
    MAT["cyclone"] = principled("cyclone", (0.55, 0.57, 0.6), rough=0.35)
    MAT["filter"] = principled("filter", (0.85, 0.85, 0.83), rough=0.8)
    MAT["silver"] = principled("button", (0.62, 0.64, 0.66), metallic=1.0, rough=0.22)
    MAT["glass"] = principled("camera glass", (0.03, 0.06, 0.09), rough=0.02, coat=1.0)
    MAT["brush"] = principled("brush", (0.15, 0.16, 0.17), rough=0.7)
    MAT["bristle"] = principled("bristle", (0.55, 0.2, 0.18), rough=0.9)
    MAT["tyre"] = principled("tyre", (0.03, 0.03, 0.03), rough=0.9)
    MAT["switch"] = principled("switch", (0.85, 0.2, 0.18), rough=0.4)
    MAT["cavity"] = principled("cavity", (0.006, 0.006, 0.007), rough=0.9)
    MAT["print"] = principled("print", (0.85, 0.86, 0.87), rough=0.4)
    MAT["skin"] = principled("skin", (0.78, 0.56, 0.45), rough=0.5)
    b = MAT["skin"].node_tree.nodes["Principled BSDF"]
    b.inputs["Subsurface Weight"].default_value = 0.25
    b.inputs["Subsurface Radius"].default_value = (1.0, 0.35, 0.2)
    b.inputs["Sheen Weight"].default_value = 0.2
    MAT["ghost"] = principled("ghost", (1.0, 0.3, 0.26), rough=0.3, alpha=0.38, emission=(1.0, 0.25, 0.2), strength=1.6)
    MAT["fx_red"] = principled("fx red", (1.0, 0.28, 0.22), alpha=0.9, emission=(1.0, 0.25, 0.2), strength=6.0)
    MAT["fx_gold"] = principled("fx gold", (1.0, 0.78, 0.35), alpha=0.9, emission=(1.0, 0.75, 0.3), strength=6.0)
    MAT["fx_teal"] = principled("fx teal", (0.24, 0.92, 0.82), alpha=0.9, emission=(0.24, 0.92, 0.82), strength=5.0)
    MAT["cloth"] = principled("cloth", (0.35, 0.55, 0.85), rough=0.95)


# ------------------------------------------------------------------ geometry

def link(o):
    bpy.context.scene.collection.objects.link(o)
    return o


def d_outline(steps=48):
    rr, ff, c = BACK_R, FRONT, CORNER
    pts = [(rr * math.cos(math.pi + math.pi * i / steps), rr * math.sin(math.pi + math.pi * i / steps)) for i in range(steps + 1)]
    pts += [(rr - c + c * math.cos((math.pi / 2) * i / 8), ff - c + c * math.sin((math.pi / 2) * i / 8)) for i in range(9)]
    pts += [(-rr + c + c * math.cos(math.pi / 2 + (math.pi / 2) * i / 8), ff - c + c * math.sin(math.pi / 2 + (math.pi / 2) * i / 8)) for i in range(9)]
    return pts


def mesh_obj(name, bm, mat, smooth=0.6):
    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)
    bm.free()
    for p in me.polygons:
        p.use_smooth = True
    try:
        me.set_sharp_from_angle(angle=smooth)
    except Exception:
        pass
    me.materials.append(mat)
    return link(bpy.data.objects.new(name, me))


def rings_solid(name, rings, mat, cap_top=True, cap_bottom=True, centre=(0.0, 0.004)):
    base = d_outline()
    bm = bmesh.new()
    loops = []
    for z, s in rings:
        loops.append([bm.verts.new(R(centre[0] + (x - centre[0]) * s, z, centre[1] + (y - centre[1]) * s)) for x, y in base])
    n = len(base)
    for a, b in zip(loops, loops[1:]):
        for i in range(n):
            bm.faces.new((a[i], a[(i + 1) % n], b[(i + 1) % n], b[i]))
    if cap_bottom:
        bm.faces.new(list(reversed(loops[0])))
    if cap_top:
        bm.faces.new(loops[-1])
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    return mesh_obj(name, bm, mat)


def rounded_box(name, x0, x1, y0, y1, z0, z1, mat, bevel=0.006, segments=3):
    """Box from robot-frame ranges (x, up y, front z), bevel applied (exports as real geometry)."""
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1.0)
    for v in bm.verts:
        v.co = Vector(((x0 + x1) / 2 + v.co.x * (x1 - x0), -((z0 + z1) / 2 + v.co.y * (z1 - z0)), (y0 + y1) / 2 + v.co.z * (y1 - y0)))
    bmesh.ops.bevel(bm, geom=bm.edges[:] + bm.verts[:], offset=bevel, segments=segments, affect="EDGES", profile=0.5)
    return mesh_obj(name, bm, mat, smooth=1.2)


def cylinder(name, r, depth, mat, axis="X", segments=32):
    bm = bmesh.new()
    bmesh.ops.create_cone(bm, cap_ends=True, segments=segments, radius1=r, radius2=r, depth=depth)
    rot = {"X": Matrix.Rotation(math.radians(90), 4, "Y"), "Y": Matrix.Rotation(math.radians(90), 4, "X"), "Z": Matrix.Identity(4)}[axis]
    bmesh.ops.transform(bm, matrix=rot, verts=bm.verts)
    return mesh_obj(name, bm, mat, smooth=0.8)


def empty(name, loc=(0, 0, 0)):
    e = bpy.data.objects.new(name, None)
    e.location = loc
    return link(e)


def parent(child, par, keep=True):
    mw = child.matrix_world.copy()
    child.parent = par
    if keep:
        child.matrix_parent_inverse = par.matrix_world.inverted()
        child.matrix_world = mw


# ------------------------------------------------------------------ the robot

def build_robot():
    root = empty("robot_root")
    S = {}
    S["body_skirt"] = rings_solid("body_skirt", [(0.006, 0.94), (0.014, 0.968), (0.05, 0.985)], MAT["skirt"], cap_top=False)
    S["body_rim"] = rings_solid("body_rim", [(0.05, 0.985), (0.058, 1.0), (0.08, 0.992), (0.088, 0.955)], MAT["titanium"], cap_top=False, cap_bottom=False)
    S["body_lid"] = rings_solid("body_lid", [(0.088, 0.955), (0.0925, 0.93), (0.096, 0.88), (0.097, 0.84)], MAT["lid"], cap_bottom=False)
    S["body_bumper"] = rounded_box("body_bumper", -0.158, 0.158, 0.016, 0.056, 0.168, 0.183, MAT["rubber"], 0.005)
    S["body_cavity"] = rounded_box("body_cavity", -0.058, 0.058, 0.072, 0.0955, -0.118, 0.078, MAT["cavity"], 0.008)
    S["body_camera"] = rounded_box("body_camera", 0.078, 0.122, 0.0935, 0.0985, 0.02, 0.09, MAT["glass"], 0.006)
    # Underside: wheels, caster, brush bay, emergency switch, cliff sensors.
    for side, x in (("left", -0.125), ("right", 0.125)):
        w = cylinder(f"body_wheel_{side}", 0.036, 0.022, MAT["tyre"], axis="X")
        w.location = R(x, 0.03, -0.01)
        S[w.name] = w
    c = cylinder("body_caster", 0.015, 0.012, MAT["tyre"], axis="X")
    c.location = R(0, 0.012, -0.13)
    S["body_caster"] = c
    S["body_switch"] = rounded_box("body_switch", 0.075, 0.105, 0.003, 0.009, -0.06, -0.04, MAT["switch"], 0.002)
    S["body_cliff"] = rounded_box("body_cliff", -0.03, 0.03, 0.004, 0.009, 0.158, 0.17, MAT["glass"], 0.002)
    for o in S.values():
        parent(o, root)

    P = {}
    # Dust bin assembly: bin, its cover (with the cyclone unit and filter underneath), the button.
    P["part_dustbin"] = rounded_box("part_dustbin", -0.056, 0.056, 0.074, 0.1, -0.115, 0.075, MAT["bin"], 0.009)
    P["part_bin_cover"] = rounded_box("part_bin_cover", -0.056, 0.056, 0.1, 0.106, -0.115, 0.075, MAT["bin"], 0.004)
    P["part_cyclone"] = rounded_box("part_cyclone", -0.044, 0.044, 0.078, 0.099, -0.1, -0.02, MAT["cyclone"], 0.006)
    P["part_filter"] = rounded_box("part_filter", -0.04, 0.04, 0.08, 0.098, -0.105, -0.085, MAT["filter"], 0.003)
    P["part_button"] = rounded_box("part_button", -0.022, 0.022, 0.106, 0.1095, 0.058, 0.072, MAT["silver"], 0.003)
    # Brush cover and brush, underneath at the front.
    P["part_brush_cover"] = rounded_box("part_brush_cover", -0.15, 0.15, 0.0, 0.006, 0.105, 0.165, MAT["skirt"], 0.004)
    br = cylinder("part_brush", 0.018, 0.27, MAT["brush"], axis="X")
    br.location = R(0, 0.02, 0.135)
    P["part_brush"] = br
    for o in P.values():
        parent(o, root)
    # Assembly hierarchy (cover, cyclone, filter and button move with the bin).
    for k in ("part_bin_cover", "part_button"):
        parent(P[k], P["part_dustbin"])
    parent(P["part_cyclone"], P["part_bin_cover"])
    parent(P["part_filter"], P["part_cyclone"])
    parent(P["part_brush"], root)

    # Ghosts: see-through copies of the moving parts, with the same hierarchy and animation.
    G = {}
    for k, o in P.items():
        g = o.copy()
        g.data = o.data.copy()
        g.data.materials.clear()
        g.data.materials.append(MAT["ghost"])
        g.name = k.replace("part_", "ghost_")
        link(g)
        G[g.name] = g
    for k, o in P.items():
        gk = k.replace("part_", "ghost_")
        if o.parent is not None and o.parent.name.startswith("part_"):
            G[gk].parent = G[o.parent.name.replace("part_", "ghost_")]
        else:
            G[gk].parent = root
        G[gk].matrix_parent_inverse = o.matrix_parent_inverse.copy()
    # A see-through whole robot, for the turn-over steps on the real robot.
    gb = rings_solid("ghost_body", [(0.006, 0.94), (0.05, 0.985), (0.058, 1.0), (0.088, 0.955), (0.097, 0.84)], MAT["ghost"])
    parent(gb, root)
    G["ghost_body"] = gb
    return root, S, P, G


# ------------------------------------------------------------------ hand

def build_hand():
    bpy.ops.import_scene.gltf(filepath=HAND_GLB)
    for o in list(bpy.data.objects):
        if o.name.startswith("Icosphere"):
            bpy.data.objects.remove(o)
    arm = next(o for o in bpy.data.objects if o.type == "ARMATURE")
    mesh = next(o for o in bpy.data.objects if o.type == "MESH" and "hand" in o.name.lower())
    arm.name = "hand_armature"
    mesh.name = "hand_mesh"
    # Realistic look: smooth the low-poly mesh (subdivide before skinning) and give it skin.
    bpy.context.view_layer.objects.active = mesh
    sub = mesh.modifiers.new("smooth", "SUBSURF")
    sub.levels = 2
    while mesh.modifiers[0].name != "smooth":
        bpy.ops.object.modifier_move_up(modifier="smooth")
    bpy.ops.object.modifier_apply(modifier="smooth")
    mesh.data.materials.clear()
    mesh.data.materials.append(MAT["skin"])
    for p in mesh.data.polygons:
        p.use_smooth = True
    root = empty("hand_root")
    arm.parent = root
    for pb in arm.pose.bones:
        pb.rotation_mode = "XYZ"
    return root, arm


FINGERS = ("thumb", "index-finger", "middle-finger", "ring-finger", "pinky-finger")


def pose_hand(arm, frame, point=0.0, grip=0.0, flat=0.0, pinch=0.0):
    """point: index out, others folded. grip: wrap round a part. flat: open palm (wiping). pinch: thumb+index."""
    for pb in arm.pose.bones:
        f = next((x for x in FINGERS if pb.name.startswith(x)), None)
        if f is None or pb.name.endswith("tip") or pb.name.endswith("metacarpal"):
            continue
        knuckle = pb.name.endswith("proximal")
        if f == "thumb":
            e = (0.55 * point + 0.35 * grip + 0.6 * pinch, -0.35 * point - 0.2 * pinch, 0)
        elif f == "index-finger":
            e = (0.05 * point + 0.8 * grip + 0.55 * pinch + 0.05 * flat, 0, 0)
        else:
            e = ((1.45 if knuckle else 1.35) * point + 0.9 * grip + 1.2 * pinch + 0.05 * flat, 0, 0)
        pb.rotation_euler = Euler(e)
        pb.keyframe_insert("rotation_euler", frame=frame)


# ------------------------------------------------------------------ effects

def chevron(name):
    bm = bmesh.new()
    w, t = 0.02, 0.0056
    pts = [(-w, 0), (0, w * 0.75), (w, 0), (w, -t), (0, w * 0.75 - t * 1.2), (-w, -t)]
    vs = [bm.verts.new((x, 0, z)) for x, z in pts]
    bm.faces.new(vs)
    bmesh.ops.solidify(bm, geom=bm.faces[:], thickness=0.003)
    return mesh_obj(name, bm, MAT["fx_red"])


def ring(name, mat, r=0.012, tube=0.0011):
    bm = bmesh.new()
    seg, mseg = 48, 6
    verts = []
    for i in range(seg):
        a = 2 * math.pi * i / seg
        row = []
        for j in range(mseg):
            b = 2 * math.pi * j / mseg
            row.append(bm.verts.new(((r + tube * math.cos(b)) * math.cos(a), (r + tube * math.cos(b)) * math.sin(a), tube * math.sin(b))))
        verts.append(row)
    for i in range(seg):
        for j in range(mseg):
            bm.faces.new((verts[i][j], verts[(i + 1) % seg][j], verts[(i + 1) % seg][(j + 1) % mseg], verts[i][(j + 1) % mseg]))
    return mesh_obj(name, bm, mat, smooth=3.0)


# ------------------------------------------------------------------ animation

def key(o, frame, loc=None, rot=None, scale=None):
    if loc is not None:
        o.location = loc
        o.keyframe_insert("location", frame=frame)
    if rot is not None:
        o.rotation_mode = "XYZ"
        o.rotation_euler = rot
        o.keyframe_insert("rotation_euler", frame=frame)
    if scale is not None:
        o.scale = (scale, scale, scale) if isinstance(scale, (int, float)) else scale
        o.keyframe_insert("scale", frame=frame)


class Guide:
    """Generates the clips: one per step, back to back, with every object keyed at each step start."""

    MOTION_S = 2.8

    def __init__(self, root, S, P, G, hand_root, arm, fx):
        self.root, self.S, self.P, self.G = root, S, P, G
        self.hand, self.arm, self.fx = hand_root, arm, fx
        self.rest = {k: o.location.copy() for k, o in {**P, **G}.items()}
        self.frame = 1
        # Persistent state between steps.
        self.flipped = False
        self.bin_out = False
        self.cover_off = False
        self.cyclone_out = False
        self.brush_cover_off = False
        self.brush_out = False
        self.tilt = 0.0
        self.animated = [root, hand_root] + list(P.values()) + list(G.values()) + list(fx.values())

    # --- state -> pose
    HELD = Vector((0.0, -0.05, 0.16))  # bin held above the robot (Blender coords, offset)

    def part_loc(self, name):
        base = self.rest[name]
        k = name.split("_", 1)[1]
        if k == "dustbin" and self.bin_out:
            return base + self.HELD
        if k == "bin_cover" and self.cover_off:
            return base + Vector((0.0, 0.0, 0.05))
        if k == "cyclone" and self.cyclone_out:
            return base + Vector((0.0, 0.0, 0.045))
        if k == "brush_cover" and self.brush_cover_off:
            return base + Vector((0.0, 0.0, -0.06))
        if k == "brush" and self.brush_out:
            return base + Vector((0.0, 0.0, -0.08))
        return base

    def root_rot(self):
        return Euler((0.0, math.pi if self.flipped else 0.0, self.tilt))

    def key_state(self, frame, hand_visible=False):
        """Keys every animated object to the current state (so any step can start on its own)."""
        key(self.root, frame, loc=Vector((0, 0, 0.1 if self.flipped else 0.0)) if self.flipped else Vector((0, 0, 0)), rot=self.root_rot())
        for k in list(self.P) + list(self.G):
            o = self.P.get(k) or self.G.get(k)
            key(o, frame, loc=self.part_loc(k), scale=1.0)
        self.G["ghost_body"].scale = (0, 0, 0)
        self.G["ghost_body"].keyframe_insert("scale", frame=frame)
        for o in self.fx.values():
            key(o, frame, scale=0.0)
        key(self.hand, frame, scale=1.0 if hand_visible else 0.0)

    # --- hand helpers
    def hand_tip_offset(self):
        bpy.context.view_layer.update()
        tip = self.arm.pose.bones["index-finger-tip"]
        return (self.arm.matrix_world @ tip.head) - self.hand.matrix_world.translation

    def place_hand(self, frame, tip_world, rot, **pose):
        pose_hand(self.arm, frame, **pose)
        self.hand.rotation_mode = "XYZ"
        self.hand.rotation_euler = rot
        self.hand.location = (0, 0, 0)
        self.hand.scale = (1, 1, 1)
        bpy.context.scene.frame_set(frame)
        pose_hand(self.arm, frame, **pose)
        bpy.context.view_layer.update()
        off = self.hand_tip_offset()
        key(self.hand, frame, loc=tip_world - off, rot=rot, scale=1.0)

    # Hand comes from the front-right, back of the hand up and out.
    HAND_ROT = Euler((0, math.radians(-18), math.radians(117)))
    HAND_ROT_UNDER = Euler((math.radians(180), math.radians(-18), math.radians(117)))

    def world(self, local_vec):
        """Robot-frame point to Blender world, honouring the robot's current flip/tilt."""
        bpy.context.view_layer.update()
        return self.root.matrix_world @ local_vec

    # --- motions
    def motion(self, step, m, f0):
        n = int(self.MOTION_S * FPS)
        kind = m["kind"]
        at = RV(m["at"])
        d = RV(m["dir"]) - R(0, 0, 0)
        travel = m["travelM"]
        f1, f2, f3, f4 = f0 + int(n * 0.25), f0 + int(n * 0.45), f0 + int(n * 0.8), f0 + n
        part_key = self.part_for(step, m)

        if kind in ("PRESS", "SWITCH"):
            under = kind == "SWITCH"
            if under and not self.flipped:
                # Tilt the robot up on its left side to reach the switch underneath.
                key(self.root, f0, rot=self.root_rot())
                self.tilt = math.radians(-38)
                key(self.root, f1, rot=self.root_rot())
            p = self.world(at)
            out = Vector((0, 0, -1)) if under and not self.flipped else Vector((0, 0, 1))
            rot = self.HAND_ROT_UNDER if under and not self.flipped else self.HAND_ROT
            self.place_hand(f0, p + out * 0.14 + Vector((0.12, -0.12, 0)), rot, point=1.0)
            self.place_hand(f1, p + out * 0.045, rot, point=1.0)
            self.place_hand(f2, p + out * 0.002, rot, point=1.0)
            self.place_hand(f2 + 4, p - out * 0.002, rot, point=1.0)
            self.place_hand(f3, p + out * 0.05, rot, point=1.0)
            self.ripple(p, f2 + 3, out)
            if not under and "part_button" in self.P:
                bl = self.part_loc("part_button")
                for k in ("part_button", "ghost_button"):
                    o = self.P.get(k) or self.G.get(k)
                    key(o, f2, loc=bl)
                    key(o, f2 + 4, loc=bl + Vector((0, 0, -0.0025)))
                    key(o, f2 + 9, loc=bl)
            if under and not self.flipped:
                self.tilt = 0.0
                key(self.root, f3, rot=Euler((0, 0, math.radians(-38))))
                key(self.root, f4, rot=self.root_rot())
            key(self.hand, f4, scale=0.0)
            return

        if kind in ("LIFT_OUT", "OPEN_LID", "DETACH", "PICK_UP", "CLICK_IN", "PUSH_IN", "EMPTY"):
            inward = kind in ("CLICK_IN", "PUSH_IN")
            names = [part_key, part_key.replace("part_", "ghost_")] if part_key else []
            objs = [self.P.get(k) or self.G.get(k) for k in names]
            start_loc = [o.location.copy() for o in objs]
            dirw = (self.root.matrix_world.to_3x3() @ d).normalized() if d.length > 0 else Vector((0, 0, 1))
            move = dirw * travel
            # Inward: the part starts out (where the previous step left it) and goes to its place.
            self.apply_state_change(kind, part_key, done=True)
            end_loc = [self.part_loc(k) for k in names]
            if inward and part_key:
                start_world = self.world_of(objs[0])
            grip_world = self.world_of(objs[0]) + Vector((0, 0, 0.012)) if objs else self.world(at)
            rot = self.HAND_ROT
            self.place_hand(f0, grip_world + Vector((0.13, -0.12, 0.14)), rot, grip=0.0, point=0.4)
            self.place_hand(f1, grip_world + Vector((0, 0, 0.004)), rot, grip=0.15)
            self.place_hand(f2, grip_world, rot, grip=1.0)
            for o, a in zip(objs, start_loc):
                key(o, f2, loc=a)
            if kind == "EMPTY":
                for o in objs:
                    key(o, f2, rot=Euler((0, 0, 0)))
                    key(o, f3, rot=Euler((math.radians(-105), 0, 0)))
                    key(o, f4, rot=Euler((0, 0, 0)))
                self.place_hand(f3, grip_world + Vector((0, 0.02, 0.02)), rot, grip=1.0)
                self.chevrons(grip_world, Vector((0, 0, -1)), f2, f3)
            else:
                for o, b in zip(objs, end_loc):
                    key(o, f3, loc=b)
                delta = (self.world_of(objs[0]) - grip_world + Vector((0, 0, 0.012))) if objs else move
                bpy.context.scene.frame_set(f3)
                tip_end = self.world_of(objs[0]) + Vector((0, 0, 0.012)) if objs else grip_world + move
                self.place_hand(f3, tip_end, rot, grip=1.0)
                self.place_hand(f4, tip_end + Vector((0.08, -0.08, 0.1)) if inward else tip_end, rot, grip=0.2 if inward else 1.0)
                self.chevrons(grip_world, (tip_end - grip_world).normalized() if (tip_end - grip_world).length > 1e-4 else Vector((0, 0, 1)), f2, f3)
                if inward:
                    self.ripple(self.world_of(objs[0]) if objs else grip_world, f3, Vector((0, 0, 1)), gold=False)
            if inward or kind == "EMPTY":
                key(self.hand, f4, scale=0.0)
            return

        if kind in ("FLIP_OVER", "FLIP_BACK"):
            key(self.hand, f0, scale=0.0)
            key(self.root, f0, loc=Vector((0, 0, 0.1 if self.flipped else 0.0)), rot=self.root_rot())
            self.G["ghost_body"].scale = (1, 1, 1)
            self.G["ghost_body"].keyframe_insert("scale", frame=f0)
            key(self.root, f1, loc=Vector((0, 0, 0.18)), rot=Euler((0, math.pi * 0.5, 0)))
            self.flipped = kind == "FLIP_OVER"
            key(self.root, f3, loc=Vector((0, 0, 0.1 if self.flipped else 0.0)), rot=self.root_rot())
            self.G["ghost_body"].keyframe_insert("scale", frame=f4)
            self.chevrons(self.world(R(0.2, 0.1, 0)), Vector((0, 0, 1)), f0, f2)
            return

        if kind == "WIPE":
            p = self.world(at)
            cloth = self.fx["fx_cloth"]
            for i, fr in enumerate(range(f0, f4, 8)):
                sway = 0.025 if i % 2 == 0 else -0.025
                self.place_hand(fr, p + Vector((sway, 0, 0.012)), self.HAND_ROT, flat=1.0)
                key(cloth, fr, loc=p + Vector((sway, 0, 0.004)), scale=1.0)
            key(cloth, f4, scale=0.0)
            key(self.hand, f4, scale=0.0)
            return

        if kind == "CLEAN":
            p = self.world(at)
            for i, fr in enumerate(range(f0, f4, 10)):
                pull = 0.03 if i % 2 else 0.0
                self.place_hand(fr, p + Vector((pull, -pull, 0.01 + pull)), self.HAND_ROT, pinch=1.0)
            self.ripple(p, f0 + 4, Vector((0, 0, 1)), gold=True)
            key(self.hand, f4, scale=0.0)
            return

        # INSPECT, RESTART: a ripple at the spot, the hand points at it.
        p = self.world(at)
        self.ripple(p, f0 + 6, Vector((0, 0, 1)), gold=True)
        self.ripple(p, f0 + 30, Vector((0, 0, 1)), gold=True)
        if kind == "INSPECT":
            self.place_hand(f0, p + Vector((0.1, -0.1, 0.2)), self.HAND_ROT, point=1.0)
            self.place_hand(f2, p + Vector((0, 0, 0.06)), self.HAND_ROT, point=1.0)
        key(self.hand, f4, scale=0.0)

    def world_of(self, o):
        bpy.context.view_layer.update()
        return o.matrix_world.translation.copy()

    def part_for(self, step, m):
        part, kind = step["part"], m["kind"]
        if part in ("DUSTBIN", "FILTER"):
            if kind == "OPEN_LID":
                return "part_bin_cover"
            if kind in ("DETACH", "PUSH_IN") and part == "FILTER":
                return "part_cyclone"
            if kind in ("LIFT_OUT", "CLICK_IN", "EMPTY"):
                return "part_dustbin"
        if part == "MAIN_BRUSH":
            label = m["label"].lower()
            if "cover" in label or kind == "CLICK_IN":
                return "part_brush_cover"
            if kind in ("LIFT_OUT", "PUSH_IN"):
                return "part_brush"
        return None

    def apply_state_change(self, kind, part_key, done):
        k = (part_key or "").replace("part_", "")
        if k == "dustbin" and kind in ("LIFT_OUT",):
            self.bin_out = True
        if k == "dustbin" and kind in ("CLICK_IN", "PUSH_IN"):
            self.bin_out = False; self.cover_off = False; self.cyclone_out = False
        if k == "bin_cover" and kind == "OPEN_LID":
            self.cover_off = True
        if k == "cyclone" and kind == "DETACH":
            self.cyclone_out = True
        if k == "cyclone" and kind == "PUSH_IN":
            self.cyclone_out = False; self.cover_off = False
        if k == "brush_cover" and kind == "LIFT_OUT":
            self.brush_cover_off = True
        if k == "brush_cover" and kind == "CLICK_IN":
            self.brush_cover_off = False
        if k == "brush" and kind == "LIFT_OUT":
            self.brush_out = True
        if k == "brush" and kind == "PUSH_IN":
            self.brush_out = False

    def ripple(self, p, frame, normal, gold=True):
        for k in range(3):
            r = self.fx[f"fx_ripple_{k}"]
            f = frame + k * 4
            rot = normal.to_track_quat("Z", "Y").to_euler()
            key(r, f - 1, loc=p + normal * 0.001, rot=rot, scale=0.0)
            key(r, f, scale=0.35)
            key(r, f + 16, scale=2.4)
            key(r, f + 17, scale=0.0)

    def chevrons(self, p, direction, f0, f1):
        rot = direction.to_track_quat("Z", "Y").to_euler()
        for k in range(3):
            c = self.fx[f"fx_chevron_{k}"]
            side = Vector((-0.075, 0, 0))
            for cyc in range(max(1, (f1 - f0) // 18)):
                a = f0 + cyc * 18 + k * 6
                if a + 14 > f1:
                    break
                key(c, a - 1, scale=0.0)
                key(c, a, loc=p + side + direction * 0.02, rot=rot, scale=1.0)
                key(c, a + 14, loc=p + side + direction * 0.11, rot=rot, scale=1.0)
                key(c, a + 15, scale=0.0)

    # --- steps
    def step(self, step):
        start = self.frame
        self.key_state(start)
        # Robot orientation the step expects (the previous turn-over step got it there).
        f = start + 6
        motions = step["motions"] or [{
            # Self-test or restart steps: a status pulse spreading round the robot while it checks itself.
            "kind": "RESTART", "at": {"x": 0.0, "y": 0.1, "z": 0.0}, "label": "Self-test",
            "dir": {"x": 0.0, "y": 1.0, "z": 0.0}, "travelM": 0.0,
        }]
        for m in motions:
            self.motion(step, m, f)
            f += int(self.MOTION_S * FPS)
        end = f + 10
        self.key_state(end - 1)
        self.frame = end
        return (start - 1) / FPS, (end - 1) / FPS


def build(procs):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.fps = FPS
    materials()
    root, S, P, G = build_robot()
    hand_root, arm = build_hand()
    fx = {}
    for k in range(3):
        fx[f"fx_chevron_{k}"] = chevron(f"fx_chevron_{k}")
        fx[f"fx_ripple_{k}"] = ring(f"fx_ripple_{k}", MAT["fx_gold"])
    cloth = rounded_box("fx_cloth", -0.035, 0.035, 0.0, 0.006, -0.03, 0.03, MAT["cloth"], 0.003)
    fx["fx_cloth"] = cloth
    guide = Guide(root, S, P, G, hand_root, arm, fx)
    index = {}
    for proc in procs:
        guide.flipped = False; guide.bin_out = guide.cover_off = guide.cyclone_out = False
        guide.brush_cover_off = guide.brush_out = False; guide.tilt = 0.0
        index[proc["id"]] = []
        for s in proc["steps"]:
            t0, t1 = guide.step(s)
            index[proc["id"]].append({"start": round(t0, 4), "end": round(t1, 4), "title": s["title"], "inHand": s["inHand"]})
    sc.frame_start, sc.frame_end = 1, guide.frame
    # Clips cut cleanly at step boundaries: constant interpolation into step starts, eased inside.
    for o in bpy.data.objects:
        for owner in (o, o.data if o.type == "ARMATURE" else None):
            pass
        ad = o.animation_data
        if ad and ad.action:
            for fc in getattr(ad.action, "fcurves", []):
                for kp in fc.keyframe_points:
                    kp.interpolation = "BEZIER"
                    kp.easing = "EASE_IN_OUT"
    return guide, index


def export(out_dir, index):
    os.makedirs(out_dir, exist_ok=True)
    # Rest transforms are taken from the current frame: use one where the hand is visible (a zero
    # rest scale breaks skinned-mesh importers).
    sc = bpy.context.scene
    hand = bpy.data.objects["hand_root"]
    for f in range(sc.frame_start, sc.frame_end + 1):
        sc.frame_set(f)
        if hand.scale.x > 0.99:
            break
    glb = os.path.join(out_dir, "vr7000_guide.glb")
    bpy.ops.export_scene.gltf(
        filepath=glb, export_format="GLB", export_animations=True, export_animation_mode="SCENE",
        export_force_sampling=True, export_frame_range=True, export_skins=True, export_apply=False,
        export_yup=True, export_texcoords=True, export_normals=True, export_cameras=False, export_lights=False,
        export_current_frame=True, export_anim_scene_split_object=False, export_anim_slide_to_zero=False,
    )
    with open(os.path.join(out_dir, "guide_index.json"), "w") as f:
        json.dump({"fps": FPS, "procedures": index}, f, indent=1)
    return glb


if __name__ == "__main__":
    procs = json.load(open(PROCS_JSON))
    guide, index = build(procs)
    glb = export(OUT_DIR, index)
    total = sum(len(v) for v in index.values())
    print("exported", glb, os.path.getsize(glb), "bytes;", total, "steps;", round(guide.frame / FPS, 1), "s of animation")
