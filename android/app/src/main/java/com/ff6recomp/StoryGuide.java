package com.ff6recomp;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

/**
 * Where the story goes next, for the companion map: read from the game's own story switches
 * ($1E80 + n / 8, bit n % 8; their meanings from ff6tools' switch names) and the characters
 * found ($1EDE). The objective texts are ours. Also the world map places that the game handles
 * with scripts rather than entrances (Figaro Castle, which moves; Vector; Kefka's Tower...).
 *
 * The main story is a list of steps, each done once its switch is set; the goal is the step after
 * the last one done, so a skipped optional step doesn't hold the guide back. Where the game lets
 * the player choose (the three scenarios, the World of Ruin's reunions), there are several goals.
 *
 * A step names its place (the map its world map entrance leads to) and, where the event script is
 * known, the room and spot where the story goes on: the trigger or NPC that sets the step's switch,
 * found by walking the ROM's event scripts. The map leads there room by room, not to the place's
 * door, nor to its treasure. Each step's switch is one the story always sets once the step is done:
 * not an optional scene (Rachel's flashback) nor one set on the way (Setzer is named in Owzer's
 * house, before the opera).
 */
final class StoryGuide {
    /** The switch bytes the snapshot sends ("sw": $1E40 to $1F5F). */
    static final class Switches {
        static final Switches NONE = new Switches(new byte[0]);
        private static final int MAP = 0x40 * 8, NPC = 0xA0 * 8;
        private final byte[] b;

        private Switches(byte[] b) {
            this.b = b;
        }

        static Switches parse(String hex) {
            if (hex == null || hex.length() < 2) return NONE;
            byte[] b = new byte[hex.length() / 2];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
            }
            return new Switches(b);
        }

        boolean known() {
            return b.length >= 0xA0;
        }

        private boolean bit(int n) {
            return n >= 0 && n / 8 < b.length && (b[n / 8] & (1 << (n % 8))) != 0;
        }

        /** A chest's treasure switch: set once opened. */
        boolean opened(int chest) {
            return bit(chest);
        }

        boolean map(int n) {
            return bit(MAP + n);
        }

        boolean npc(int n) {
            return bit(NPC + n);
        }

        boolean same(Switches o) {
            return java.util.Arrays.equals(b, o.b);
        }
    }

    /** A place to go: a field map (found through its entrance on the world map) or a world tile;
     *  inside it, the room `story` and its spot sx, sy where the story goes on (-1: not known). */
    static final class Goal {
        final String title, hint;
        final int world, map;
        final float x, y;
        int story = NONE, sx = -1, sy = -1;
        /** Reached aboard the airship: on the world map, the way leads to where it is parked. */
        boolean aboard;

        Goal(String title, String hint, int world, int map, float x, float y) {
            this.title = title;
            this.hint = hint;
            this.world = world;
            this.map = map;
            this.x = x;
            this.y = y;
        }

        boolean placed() {
            return map >= 0 || x >= 0;
        }
    }

    static final int BALANCE = 0, RUIN = 1;
    private static final int NONE = -1;
    /** Not a map: the castle, wherever it stands (figaro()). */
    private static final int FIGARO = -2;
    // world tiles of places reached by scripts: the middle of their triggers
    private static final float[] VECTOR = {121, 187.5f}, THAMASA_WOB = {250.5f, 128.5f},
            IMPERIAL_CAMP = {179.5f, 71.5f}, KEFKAS_TOWER = {137.5f, 197.5f}, PHOENIX_CAVE = {118.5f, 157.5f},
            VELDT_WOB = {203.5f, 131.5f}, VELDT_WOR = {217.5f, 85.5f};

    /** Joined on the world map by more than an exit: the castle's trip under the sand, both worlds
     *  (x, y, x, y), and South Figaro's cave, whose far side is a script (WoB). */
    static final int[][] PORTALS = {{64, 76, 30, 48, 73, 93, 75, 102}, {81, 85, 53, 58}};

    private static final class Step {
        final int done;
        final String title, hint;
        final int map;
        final float[] at;
        /** The player may skip it: a later step done passes it by. */
        boolean optional, aboard;
        /** The room where the story goes on, and the trigger or NPC there (-1: the room only). */
        int story = NONE, sx = -1, sy = -1;

        Step(int done, String title, String hint, int map, float[] at) {
            this.done = done;
            this.title = title;
            this.hint = hint;
            this.map = map;
            this.at = at;
        }

        Step optional() {
            optional = true;
            return this;
        }

        /** Where the step's event starts: field map `room`, at tile x, y (-1, -1: anywhere in it). */
        Step in(int room, int x, int y) {
            story = room;
            sx = x;
            sy = y;
            return this;
        }

        /** Done aboard the airship: lead to where it is parked. */
        Step aboard() {
            aboard = true;
            return this;
        }
    }

    private static Step step(int done, String title, String hint, int map) {
        return new Step(done, title, hint, map, null);
    }

    private static Step at(int done, String title, String hint, float[] at) {
        return new Step(done, title, hint, NONE, at);
    }

    /** The scenarios' place in the World of Balance list. */
    private static final int SCENARIOS = -100;

    private static final Step[] BALANCE_STEPS = {
        step(3, Lang.mark("Escape the Narshe mines"), Lang.mark("Run deeper into the mines below Narshe. Help is on the way."), NONE),
        step(4, Lang.mark("Go to Figaro Castle"), Lang.mark("King Edgar rules the desert castle south of Narshe, a friend of the Returners."), FIGARO).in(58, 101, 42),
        step(6, Lang.mark("Stay at Figaro Castle"), Lang.mark("Talk with Edgar and rest. The Empire is coming."), FIGARO),
        step(16, Lang.mark("Cross Mt. Kolts"), Lang.mark("Take the cave south to South Figaro, then climb Mt. Kolts to the east."), 95).in(98, 10, 32),
        step(24, Lang.mark("Find the Returners"), Lang.mark("The rebels' hideout is in the hills north of Mt. Kolts."), 108).in(109, -1, -1),
        step(26, Lang.mark("Ride the Lete River"), Lang.mark("The river behind the hideout runs north toward Narshe."), 108).in(113, 31, 51),
        step(SCENARIOS, null, null, NONE),
        step(70, Lang.mark("Defend Narshe"), Lang.mark("Hold the cliffs above Narshe against Kefka's troops."), 20).in(22, -1, -1),
        step(268, Lang.mark("Follow Terra west"), Lang.mark("Terra flew west. Figaro Castle can travel under the sand: inside, ask to move the castle."), FIGARO).in(61, 6, 33),
        step(84, Lang.mark("Search Zozo"), Lang.mark("Terra was seen in Zozo, the rainy town of thieves south of Jidoor. Climb to the top of the town."), 221).in(226, -1, -1),
        step(367, Lang.mark("Find Setzer at the Opera House"), Lang.mark("The gambler Setzer plans to steal the opera's star. Talk to the impresario at the opera house."), 237).in(237, 60, 48),
        new Step(94, Lang.mark("Fly to the Southern Continent"), Lang.mark("Go below deck on the Blackjack and ask to fly to the Empire's continent."), NONE, null).in(7, 12, 8).aboard(),
        new Step(95, Lang.mark("Infiltrate Vector"), Lang.mark("Sneak into the Magitek Factory in the imperial capital."), NONE, VECTOR).in(263, 41, 32),
        new Step(107, Lang.mark("Escape the Magitek Research Facility"), Lang.mark("Find a way out through the facility's mine carts."), NONE, VECTOR),
        step(112, Lang.mark("Return to Zozo"), Lang.mark("Terra is waiting in Zozo."), 221).in(226, -1, -1),
        step(121, Lang.mark("Open the Sealed Gate"), Lang.mark("Go through the Imperial Observation Post to the cave beyond it."), 382).in(391, 8, 21),
        new Step(125, Lang.mark("Attend Vector's banquet"), Lang.mark("Talk to every soldier, then dine. Good answers earn a Tintinnabulum; a perfect dinner, a Ward Bangle too."), NONE, VECTOR).in(251, 80, 20),
        step(137, Lang.mark("Sail from Albrook"), Lang.mark("Board the ship in Albrook with General Leo to look for the espers."), 323).in(332, 12, 15),
        new Step(142, Lang.mark("Rest in Thamasa"), Lang.mark("Meet Strago and Relm, then stay the night at Thamasa's inn."), NONE, THAMASA_WOB).in(346, 24, 15),
        new Step(144, Lang.mark("Help Thamasa"), Lang.mark("A house is on fire in Thamasa."), NONE, THAMASA_WOB).in(351, 46, 53),
        step(153, Lang.mark("Climb Esper Mountain"), Lang.mark("The espers hide in the mountains north of Thamasa."), 375).in(375, 15, 17),
        new Step(157, Lang.mark("Return to Thamasa"), Lang.mark("Report back in Thamasa."), NONE, THAMASA_WOB),
        step(164, Lang.mark("Reach the Floating Continent"), Lang.mark("Take the Blackjack up to the continent in the sky."), NONE),
    };

    /** The three scenarios after the Lete River: done switch, then steps in order. */
    private static final Step[][] SCENARIO_STEPS = {
        {   // Terra, Edgar and Banon: the guards turn Banon away, so the way in is the mine at the
            // town's southwest corner (its trigger sets 32), then the elder's house (33)
            step(32, Lang.mark("Take Banon to Narshe"), Lang.mark("Terra, Edgar and Banon go north to Narshe. The guards won't let Banon in, so find another way into town."), 20).in(20, 15, 57),
            step(33, Lang.mark("Meet Narshe's elder"), Lang.mark("Banon wants to talk with the elder at his house."), 20).in(30, 66, 35),
        },
        {   // Locke: the scenario ends with the TunnelArmr fight (30)
            step(29, Lang.mark("Rescue Celes"), Lang.mark("The Empire holds South Figaro. Slip past its soldiers to the prisoner below the mansion."), 75).in(83, 57, 6),
            step(30, Lang.mark("Escape through the cave"), Lang.mark("Leave South Figaro through the cave to the north."), 71),
        },
        {   // Sabin
            new Step(55, Lang.mark("Escape the Imperial Camp"), Lang.mark("Sabin and Shadow reach the Empire's camp near Doma."), 117, IMPERIAL_CAMP),
            step(59, Lang.mark("Ride the Phantom Train"), Lang.mark("The forest south of the camp hides a ghostly train."), 132),
            step(60, Lang.mark("Reach Baren Falls"), Lang.mark("Leave the train's station and follow the river to the falls."), 166).in(156, 13, 12),
            new Step(63, Lang.mark("Cross the Veldt"), Lang.mark("The wild Veldt lies past the falls. Someone lives there."), NONE, VELDT_WOB).optional(),
            step(65, Lang.mark("Find a Diving Helmet"), Lang.mark("Search the Crescent Mountain cave across the Veldt for a diving helmet."), 167).in(167, 25, 17),
            step(67, Lang.mark("Reach Nikeah"), Lang.mark("Dive through the Serpent Trench from the Crescent Mountain cave."), 169),
            step(68, Lang.mark("Sail toward Narshe"), Lang.mark("Take the ferry from Nikeah's docks to go on to Narshe."), 169).in(187, 17, 15),
        },
    };
    private static final String[] SCENARIO_NAMES = {Lang.mark("Terra's scenario"), Lang.mark("Locke's scenario"),
            Lang.mark("Sabin's scenario")};
    private static final int[] SCENARIO_LEAD = {0, 1, 5};           // Terra, Locke, Sabin

    private static final Step[] RUIN_STEPS = {
        step(179, Lang.mark("Care for Cid"), Lang.mark("Catch healthy fish on the island's beach and feed Cid."), 396).in(397, 100, 38),
        step(757, Lang.mark("Look for your friends"), Lang.mark("Raft off the island, then follow the rumors from Albrook to Tzen."), 305).optional(),
        step(171, Lang.mark("Sail from Nikeah"), Lang.mark("A band of thieves meets in Nikeah's café."), 169).in(172, 26, 32),
        step(172, Lang.mark("Sail from Nikeah"), Lang.mark("Board the thieves' ship at Nikeah's docks."), 169).in(187, 17, 15),
        step(198, Lang.mark("Follow Gerad to Figaro"), Lang.mark("Trail the thieves from South Figaro through the cave to Figaro Castle."), FIGARO),
        step(202, Lang.mark("Find Setzer in Kohlingen"), Lang.mark("Setzer is said to be in Kohlingen."), 189).in(191, 23, 15),
        step(205, Lang.mark("Raise the Falcon"), Lang.mark("Setzer's old friend rests in Darill's Tomb."), 297),
    };

    /** After the Falcon: the reunions, in any order, then the tower. */
    private static final Step[] REUNIONS = {
        step(191, Lang.mark("Terra in Mobliz"), Lang.mark("Visit the children of Mobliz."), 158),
        step(210, Lang.mark("Cyan on Mt. Zozo"), Lang.mark("Climb Mt. Zozo, behind the town of Zozo."), 221).in(180, 44, 55),
        step(217, Lang.mark("Relm in Jidoor"), Lang.mark("Owzer's mansion in Jidoor needs help."), 198).in(209, -1, -1),
        step(186, Lang.mark("Strago at the Cultists' Tower"), Lang.mark("Bring Relm to the Cultists' Tower."), 362).in(362, 8, 13),
        at(215, Lang.mark("Locke in the Phoenix Cave"), Lang.mark("A cave in the eastern mountains holds what Locke seeks."), PHOENIX_CAVE),
        at(763, Lang.mark("Gau on the Veldt"), Lang.mark("Bring Sabin to the Veldt and wait for Gau after a battle."), VELDT_WOR),
        step(755, Lang.mark("Shadow in the Cave on the Veldt"), Lang.mark("Someone is lost in the cave on the Veldt."), 353),
        step(762, Lang.mark("Mog in the Narshe mines"), Lang.mark("Search the mines below Narshe."), 32).in(44, 121, 46),
        step(765, Lang.mark("Umaro in the Narshe mines"), Lang.mark("Bring Mog to the yeti's cave in the mines."), 32),
        step(764, Lang.mark("Gogo in the Zone Eater"), Lang.mark("Let the Zone Eater on Triangle Island swallow the party."), NONE),
    };

    private StoryGuide() {
    }

    /** The world the story is in. */
    static int world(Switches s) {
        return s.map(164) ? RUIN : BALANCE;
    }

    /** Field maps of the World of Balance that only story events lead to: the Imperial Camp, the
     *  Phantom Train, the Serpent Trench, Vector's palace and Magitek works, Thamasa's burning
     *  house and the Floating Continent. */
    private static final int[] BALANCE_EVENT_MAPS = {117, 146, 147, 153, 175, 250, 252, 262, 263, 271, 351, 393, 394};

    /** Field map `map` is gone once the world falls: only the World of Balance leads there. */
    static boolean balanceOnly(MapData data, int map) {
        if (data != null && data.worlds(map) == 1) return true;
        for (int m : BALANCE_EVENT_MAPS) if (m == map) return true;
        return false;
    }

    /** The next goals, most likely first; empty before the switches are known. `party` is the
     *  actors in the player's party (0 Terra, 1 Locke, 5 Sabin...). */
    static List<Goal> goals(Switches s, int[] party) {
        List<Goal> goals = new ArrayList<>();
        if (!s.known()) return goals;
        if (world(s) == BALANCE) {
            int next = next(s, BALANCE_STEPS);
            if (next < BALANCE_STEPS.length && BALANCE_STEPS[next].done == SCENARIOS) {
                scenarios(s, party, goals);
                if (goals.isEmpty()) goals.add(goal(s, BALANCE, step(69, Lang.mark("Regroup in Narshe"), Lang.mark("Everyone meets at the elder's house in Narshe."), 20).in(30, 66, 35)));
            } else if (next < BALANCE_STEPS.length) {
                goals.add(goal(s, BALANCE, BALANCE_STEPS[next]));
            }
            return goals;
        }
        int next = next(s, RUIN_STEPS);
        if (next < RUIN_STEPS.length) {
            goals.add(goal(s, RUIN, RUIN_STEPS[next]));
            return goals;
        }
        for (Step r : REUNIONS) if (!s.map(r.done)) goals.add(goal(s, RUIN, r));
        goals.add(new Goal(Lang.t("Kefka's Tower"), Lang.t("When the party is ready, fly to the tower and end this."), RUIN, NONE,
                KEFKAS_TOWER[0], KEFKAS_TOWER[1]));
        return goals;
    }

    /** The first step not done after the last required one done, so steps the player skipped
     *  (or whose switch reads oddly) don't hold the guide back. */
    private static int next(Switches s, Step[] steps) {
        int last = -1;
        for (int i = 0; i < steps.length; i++) if (!steps[i].optional && done(s, steps[i])) last = i;
        for (int i = last + 1; i < steps.length; i++) if (!done(s, steps[i])) return i;
        return steps.length;
    }

    private static boolean done(Switches s, Step st) {
        if (st.done == SCENARIOS) return s.map(69);
        if (st.done == 179) return s.map(179) || s.map(180);        // Cid recovered, or didn't
        return s.map(st.done);
    }

    private static void scenarios(Switches s, int[] party, List<Goal> goals) {
        int lead = -1;
        for (int i = 0; i < SCENARIO_LEAD.length && lead < 0; i++) {
            for (int actor : party) if (actor == SCENARIO_LEAD[i]) lead = i;
        }
        for (int k = -1; k < SCENARIO_STEPS.length; k++) {
            int i = k < 0 ? lead : k;                           // the party's own scenario first
            if (i < 0 || (k >= 0 && k == lead)) continue;
            Step[] steps = SCENARIO_STEPS[i];
            if (done(s, steps[steps.length - 1])) continue;
            int next = next(s, steps);
            if (next >= steps.length) continue;
            Step st = steps[next];
            Goal g = goal(s, BALANCE, st);
            goals.add(withStory(new Goal(g.title, Lang.t(SCENARIO_NAMES[i]) + ": " + g.hint, g.world, g.map, g.x, g.y), st));
        }
    }

    private static Goal goal(Switches s, int world, Step st) {
        Goal g;
        if (st.map == FIGARO) {
            float[] at = figaro(s, world);
            g = new Goal(Lang.t(st.title), Lang.t(st.hint), world, NONE, at[0], at[1]);
        } else if (st.at != null) {
            g = new Goal(Lang.t(st.title), Lang.t(st.hint), world, st.map, st.at[0], st.at[1]);
        } else {
            g = new Goal(Lang.t(st.title), Lang.t(st.hint), world, st.map, -1, -1);
        }
        return withStory(g, st);
    }

    private static Goal withStory(Goal g, Step st) {
        g.story = st.story;
        g.sx = st.sx;
        g.sy = st.sy;
        g.aboard = st.aboard;
        return g;
    }

    /** Where Figaro Castle stands: in the eastern desert, or after its trip under the sand, by
     *  Kohlingen (the middle of the castle's trigger). */
    static float[] figaro(Switches s, int world) {
        boolean west = world == BALANCE ? s.map(268) && !s.map(267) : s.map(220) && !s.map(262);
        if (world == BALANCE) return west ? new float[] {31, 48.5f} : new float[] {65, 76.5f};
        return west ? new float[] {54, 58.5f} : new float[] {82, 85.5f};
    }

    /** Places on world `world` that scripts handle, for the map's pins. */
    static List<MapData.Pin> landmarks(Switches s, int world, IntFunction<String> place) {
        List<MapData.Pin> pins = new ArrayList<>();
        float[] f = figaro(s, world);
        pins.add(new MapData.Pin(f[0], f[1], place.apply(55), MapData.Pin.CASTLE, 55));
        if (world == BALANCE) {
            pins.add(new MapData.Pin(VECTOR[0], VECTOR[1], place.apply(242), MapData.Pin.TOWN, 242));
            pins.add(new MapData.Pin(THAMASA_WOB[0], THAMASA_WOB[1], place.apply(340), MapData.Pin.TOWN, 340));
            pins.add(new MapData.Pin(VELDT_WOB[0], VELDT_WOB[1], Lang.t("Veldt"), MapData.Pin.PLACE, -1));
            if (s.map(24) && !s.map(69)) {                      // the camp stands during the scenarios
                pins.add(new MapData.Pin(IMPERIAL_CAMP[0], IMPERIAL_CAMP[1], place.apply(117), MapData.Pin.PLACE, 117));
            }
        } else {
            pins.add(new MapData.Pin(KEFKAS_TOWER[0], KEFKAS_TOWER[1], place.apply(334), MapData.Pin.DUNGEON, 334));
            pins.add(new MapData.Pin(PHOENIX_CAVE[0], PHOENIX_CAVE[1], place.apply(318), MapData.Pin.DUNGEON, 318));
            pins.add(new MapData.Pin(VELDT_WOR[0], VELDT_WOR[1], Lang.t("Veldt"), MapData.Pin.PLACE, -1));
        }
        return pins;
    }
}
