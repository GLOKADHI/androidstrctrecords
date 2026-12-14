@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.Locale

/**
 * StrictRecords Authoritative Food & Dish Catalogue.
 *
 * Implements:
 * 1. Categorised food catalogue with rich varieties for:
 *    - DOSA (18 varieties: Plain, Ghee, Masala, Ghee Masala, Onion, Podi, Ghee Podi, Rava, Onion Rava, Paper, Set, Mysore Masala, Paneer, Mushroom, Cheese, Egg, Chicken, Vegetable)
 *    - IDLI (9 varieties: Plain, Mini, Podi, Ghee Podi, Sambar, Rava, Thatte, Kanchipuram, Stuffed)
 *    - CHAPATHI (8 varieties: Plain, Wheat, Multigrain, Aloo, Paneer, Vegetable, Ghee, Stuffed)
 *    - ROTI (7 varieties: Plain, Phulka, Tandoori, Butter, Roomali, Missi, Multigrain)
 *    - NAAN (7 varieties: Plain, Butter, Garlic, Cheese, Paneer, Stuffed, Peshawari)
 *    - SANDWICH (12 varieties: Plain Veg, Grilled Veg, Cheese, Paneer, Mushroom, Mushroom Cheese, Corn, Vegetable Club, Egg, Chicken, Grilled Chicken, Paneer Grilled)
 *    - RICE AND OTHER FOODS (30 varieties: White Rice, Brown Rice, Lemon Rice, Tomato Rice, Curd Rice, Tamarind Rice, Coconut Rice, Vegetable Rice, Egg Fried Rice, Chicken Fried Rice, Chicken Biryani, Vegetable Biryani, Oats, Kanji, Pongal, Upma, Poori, Parotta, Bread, Eggs, Chicken, Fish, Fish 65, Chicken 65, Chicken Lollipop, Dal, Sambar, Chutney, Vegetable Curry, Other Custom Foods)
 * 2. Separation of COUNTABLE foods (Dosa, Idli, Chapathi, Roti, Naan, Sandwich, etc.) vs VOLUME-BASED foods (Rice, Oats, Kanji, Porridge, etc.).
 * 3. Search, autocomplete, category filtering, and custom dish entry.
 * 4. Extensible catalogue architecture.
 */
object FoodCatalog {

    enum class Classification {
        COUNTABLE,
        VOLUME_BASED
    }

    data class FoodVariety(
        val name: String,
        val defaultIngredients: String = "",
        val defaultCookingMethod: String = "",
        val defaultPieceCount: Int = 1,
        val defaultUnit: String = "Pieces"
    )

    data class FoodCategory(
        val id: String,
        val displayName: String,
        val icon: String,
        val classification: Classification,
        val varieties: List<FoodVariety>
    )

    val CATEGORIES: List<FoodCategory> = listOf(
        // 1. DOSAS (18 varieties)
        FoodCategory(
            id = "DOSA",
            displayName = "Dosas",
            icon = "🥞",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Dosa", "Fermented rice and urad dal batter", "Tawa roasted on griddle", 1, "Pieces"),
                FoodVariety("Ghee Dosa", "Rice-dal batter, pure clarified butter (ghee)", "Tawa crisp-roasted with ghee", 1, "Pieces"),
                FoodVariety("Masala Dosa", "Rice-dal batter, spiced mashed potato masala, mustard seeds", "Tawa roasted, stuffed with potato masala", 1, "Pieces"),
                FoodVariety("Ghee Masala Dosa", "Rice-dal batter, pure ghee, spiced potato masala", "Crisp-roasted with ghee, stuffed with potato masala", 1, "Pieces"),
                FoodVariety("Onion Dosa", "Rice-dal batter, finely chopped red onions, green chillies", "Tawa roasted with caramelized chopped onions", 1, "Pieces"),
                FoodVariety("Podi Dosa", "Rice-dal batter, spiced idli podi (gunpowder), sesame oil / ghee", "Tawa roasted coated with aromatic spiced podi", 1, "Pieces"),
                FoodVariety("Ghee Podi Dosa", "Rice-dal batter, clarified butter (ghee), spiced gunpowder podi", "Crisp-roasted with ghee and gunpowder podi", 1, "Pieces"),
                FoodVariety("Rava Dosa", "Semolina (rava), rice flour, cumin seeds, black pepper", "Crispy lacy tawa roasted semolina crepe", 1, "Pieces"),
                FoodVariety("Onion Rava Dosa", "Semolina (rava), chopped onions, cumin, green chillies", "Lacy crispy tawa roasted with browned onions", 1, "Pieces"),
                FoodVariety("Paper Dosa", "Fine fermented batter, ghee", "Extra-thin ultra-crisp extended tawa roasted crepe", 1, "Pieces"),
                FoodVariety("Set Dosa", "Soft fermented batter, poha (flattened rice), yogurt", "Spongy light golden tawa-cooked dosas", 3, "Pieces"),
                FoodVariety("Mysore Masala Dosa", "Rice-dal batter, fiery red garlic-chilli chutney spread, potato masala", "Crispy roasted with spicy inner chutney glaze", 1, "Pieces"),
                FoodVariety("Paneer Dosa", "Rice-dal batter, grated spiced cottage cheese (paneer)", "Tawa roasted stuffed with seasoned paneer", 1, "Pieces"),
                FoodVariety("Mushroom Dosa", "Rice-dal batter, sauteed button mushrooms, spices", "Tawa roasted stuffed with seasoned mushroom masala", 1, "Pieces"),
                FoodVariety("Cheese Dosa", "Rice-dal batter, shredded mozzarella / cheddar cheese", "Tawa roasted with melted cheese filling", 1, "Pieces"),
                FoodVariety("Egg Dosa", "Rice-dal batter, whole beaten egg, black pepper, onions", "Tawa roasted with egg spread cooked over crepe", 1, "Pieces"),
                FoodVariety("Chicken Dosa", "Rice-dal batter, shredded spiced chicken sukka / masala", "Tawa roasted stuffed with savory chicken filling", 1, "Pieces"),
                FoodVariety("Vegetable Dosa", "Rice-dal batter, mixed grated vegetables (carrot, cabbage, peas)", "Tawa roasted with wholesome vegetable filling", 1, "Pieces")
            )
        ),

        // 2. IDLI (9 varieties)
        FoodCategory(
            id = "IDLI",
            displayName = "Idli",
            icon = "⚪",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Idli", "Fermented parboiled rice and urad dal batter", "Steam cooked in idli plates", 2, "Pieces"),
                FoodVariety("Mini Idli", "Fermented rice-dal batter", "Steamed mini bite-sized button idlis", 14, "Pieces"),
                FoodVariety("Podi Idli", "Steamed idlis tossed in spiced idli podi and sesame oil", "Steamed and tossed in podi", 2, "Pieces"),
                FoodVariety("Ghee Podi Idli", "Steamed idlis bathed in warm clarified ghee and gunpowder podi", "Steamed and tossed in ghee-podi", 2, "Pieces"),
                FoodVariety("Sambar Idli", "Steamed idlis soaked in piping hot lentil vegetable sambar", "Steamed and immersed in sambar", 2, "Pieces"),
                FoodVariety("Rava Idli", "Roasted semolina (rava), curd, mustard seeds, cashew nuts", "Steam cooked semolina cakes", 2, "Pieces"),
                FoodVariety("Thatte Idli", "Fermented rice batter with tapioca pearls", "Flat wide plate-steamed spongy idli", 1, "Pieces"),
                FoodVariety("Kanchipuram Idli", "Coarse rice-dal batter, cumin, pepper, dried ginger, ghee", "Steamed cylindrical seasoned idli", 1, "Pieces"),
                FoodVariety("Stuffed Idli", "Fermented rice batter stuffed with seasoned vegetable / spiced potato filling", "Steamed layered stuffed idli cakes", 2, "Pieces")
            )
        ),

        // 3. CHAPATHI (8 varieties)
        FoodCategory(
            id = "CHAPATHI",
            displayName = "Chapathi",
            icon = "🫓",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Chapathi", "Whole wheat flour (atta), water, salt", "Tawa pan-roasted flatbread", 2, "Pieces"),
                FoodVariety("Wheat Chapathi", "100% stoneground whole wheat flour", "Tawa pan-toasted whole wheat flatbread", 2, "Pieces"),
                FoodVariety("Multigrain Chapathi", "Wheat, oats, ragi, barley, soy flour blend", "Tawa pan-roasted multigrain flatbread", 2, "Pieces"),
                FoodVariety("Aloo Chapathi", "Whole wheat flatbread stuffed with spiced mashed potatoes", "Tawa roasted stuffed flatbread", 2, "Pieces"),
                FoodVariety("Paneer Chapathi", "Whole wheat flatbread stuffed with seasoned grated paneer", "Tawa roasted paneer flatbread", 2, "Pieces"),
                FoodVariety("Vegetable Chapathi", "Whole wheat flatbread kneaded or stuffed with minced spiced vegetables", "Tawa roasted vegetable flatbread", 2, "Pieces"),
                FoodVariety("Ghee Chapathi", "Whole wheat dough brushed and layered with pure ghee", "Tawa roasted layered flatbread with ghee", 2, "Pieces"),
                FoodVariety("Stuffed Chapathi", "Whole wheat dough stuffed with seasoned lentils, cauliflower or mixed filling", "Tawa pan-toasted stuffed flatbread", 2, "Pieces")
            )
        ),

        // 4. ROTI (7 varieties)
        FoodCategory(
            id = "ROTI",
            displayName = "Roti",
            icon = "🍘",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Roti", "Whole wheat flour, water", "Tawa roasted flatbread", 2, "Pieces"),
                FoodVariety("Phulka", "Whole wheat flour, water", "Tawa toasted then puffed directly on open flame", 3, "Pieces"),
                FoodVariety("Tandoori Roti", "Whole wheat flour, yogurt, pinch of baking soda", "Clay oven tandoor baked crisp flatbread", 2, "Pieces"),
                FoodVariety("Butter Roti", "Whole wheat flatbread generously brushed with melted dairy butter", "Tandoor / tawa baked with butter", 2, "Pieces"),
                FoodVariety("Roomali Roti", "Fine refined flour and wheat flour stretched handkerchief-thin", "Cooked on inverted hot iron wok (kadhai)", 1, "Pieces"),
                FoodVariety("Missi Roti", "Besan (gram flour) blended with whole wheat flour, ajwain, onions", "Tawa / tandoor roasted spiced flatbread", 2, "Pieces"),
                FoodVariety("Multigrain Roti", "Whole wheat, gram flour, jowar, bajra, fenugreek leaves", "Pan-toasted nutrient-dense artisan roti", 2, "Pieces")
            )
        ),

        // 5. NAAN (7 varieties)
        FoodCategory(
            id = "NAAN",
            displayName = "Naan",
            icon = "🥖",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Naan", "Leavened maida flour dough, yogurt, nigella seeds", "Baked on tandoor clay wall", 1, "Pieces"),
                FoodVariety("Butter Naan", "Leavened flatbread brushed with warm churned butter", "Tandoor baked with butter glaze", 1, "Pieces"),
                FoodVariety("Garlic Naan", "Leavened dough topped with minced garlic and coriander", "Tandoor baked with aromatic toasted garlic", 1, "Pieces"),
                FoodVariety("Cheese Naan", "Leavened dough stuffed with melted mozzarella and cheese", "Tandoor baked stuffed flatbread", 1, "Pieces"),
                FoodVariety("Paneer Naan", "Leavened dough stuffed with spiced grated cottage cheese", "Tandoor baked stuffed paneer flatbread", 1, "Pieces"),
                FoodVariety("Stuffed Naan", "Leavened flatbread filled with seasoned potatoes, peas and spices", "Tandoor baked stuffed flatbread", 1, "Pieces"),
                FoodVariety("Peshawari Naan", "Leavened dough stuffed with crushed almonds, raisins, coconut and cardamom", "Tandoor baked sweet nutty royal naan", 1, "Pieces")
            )
        ),

        // 6. SANDWICH (12 varieties)
        FoodCategory(
            id = "SANDWICH",
            displayName = "Sandwich",
            icon = "🥪",
            classification = Classification.COUNTABLE,
            varieties = listOf(
                FoodVariety("Plain Veg Sandwich", "Bread slices, sliced cucumbers, tomatoes, butter, green chutney", "Cold assembled sliced sandwich", 1, "Sandwiches"),
                FoodVariety("Grilled Veg Sandwich", "Bread, sliced vegetables, spices, green chutney, butter", "Toasted on contact panini grill", 1, "Sandwiches"),
                FoodVariety("Cheese Sandwich", "Bread slices, cheddar / processed cheese slices, herbs", "Toasted / grilled until cheese melts", 1, "Sandwiches"),
                FoodVariety("Paneer Sandwich", "Bread, spiced crumbled cottage cheese, capsicum, onions", "Pan toasted / grilled", 1, "Sandwiches"),
                FoodVariety("Mushroom Sandwich", "Bread, sauteed button mushrooms, garlic, black pepper, herbs", "Grilled sandwich", 1, "Sandwiches"),
                FoodVariety("Mushroom Cheese Sandwich", "Bread, sauteed mushrooms, melted mozzarella cheese", "Hot-pressed grilled sandwich", 1, "Sandwiches"),
                FoodVariety("Corn Sandwich", "Bread, sweet corn kernels, melted cheese, black pepper, butter", "Golden toasted sweet corn sandwich", 1, "Sandwiches"),
                FoodVariety("Vegetable Club Sandwich", "Three-tier bread slices, layered lettuce, tomato, cucumber, cheese and mayo", "Toasted double-decker club sandwich", 1, "Sandwiches"),
                FoodVariety("Egg Sandwich", "Bread slices, boiled egg slices or seasoned omelette, pepper", "Pan toasted egg sandwich", 1, "Sandwiches"),
                FoodVariety("Chicken Sandwich", "Bread, shredded boiled or roasted chicken breast, herbs", "Toasted chicken sandwich", 1, "Sandwiches"),
                FoodVariety("Grilled Chicken Sandwich", "Bread, spiced grilled chicken breast fillet, lettuce, sauce", "Contact-grilled sandwich", 1, "Sandwiches"),
                FoodVariety("Paneer Grilled Sandwich", "Bread, spiced marinated paneer tikka slices, mint chutney, butter", "Golden grill-pressed artisanal sandwich", 1, "Sandwiches")
            )
        ),

        // 7. RICE AND OTHER FOODS (30 varieties)
        FoodCategory(
            id = "RICE_AND_OTHER",
            displayName = "Rice and Other Foods",
            icon = "🍚",
            classification = Classification.VOLUME_BASED,
            varieties = listOf(
                FoodVariety("White Rice", "Polished white rice, water", "Boiled and drained / pressure cooked", 1, "Servings"),
                FoodVariety("Brown Rice", "Whole grain brown rice with bran intact", "Boiled / pressure cooked whole grain", 1, "Servings"),
                FoodVariety("Lemon Rice", "Cooked rice, fresh lemon juice, mustard seeds, curry leaves, peanuts", "Tempered rice preparation", 1, "Servings"),
                FoodVariety("Tomato Rice", "Cooked rice, spiced ripe tomato gravy, onions, garam masala", "Sauteed tomato rice", 1, "Servings"),
                FoodVariety("Curd Rice", "Cooked soft rice, fresh yogurt, milk, mustard tempering, ginger", "Mashed rice with tempered curd", 1, "Servings"),
                FoodVariety("Tamarind Rice", "Cooked rice tossed in spiced tangy tamarind paste, peanuts, sesame", "Authentic South Indian puliyodharai", 1, "Servings"),
                FoodVariety("Coconut Rice", "Cooked basmati rice, freshly grated coconut, cashews, mustard seeds", "Tempered coconut aromatic rice", 1, "Servings"),
                FoodVariety("Vegetable Rice", "Long grain rice, diced carrots, green beans, green peas, whole spices", "Gently spiced vegetable pulao", 1, "Servings"),
                FoodVariety("Egg Fried Rice", "Wok-tossed rice, scrambled eggs, spring onions, soy sauce, white pepper", "High heat wok fried rice", 1, "Servings"),
                FoodVariety("Chicken Fried Rice", "Wok-tossed rice, shredded cooked chicken, vegetables, soy sauce", "Chinese-style wok fried chicken rice", 1, "Servings"),
                FoodVariety("Chicken Biryani", "Fragrant basmati rice, marinated spiced chicken pieces, saffron, herbs", "Slow-cooked dum sealed pot biryani", 1, "Servings"),
                FoodVariety("Vegetable Biryani", "Basmati rice, mixed vegetables, fried onions, mint, biryani spices", "Dum-cooked fragrant vegetable biryani", 1, "Servings"),
                FoodVariety("Oats", "Rolled or steel-cut oats, water / milk, pinch of salt", "Simmered hot cereal porridge", 1, "Servings"),
                FoodVariety("Kanji", "Rice or millet gruel, buttermilk, tempered shallots, ginger", "Slow boiled light porridge", 1, "Servings"),
                FoodVariety("Pongal", "Short grain rice and split yellow moong dal cooked soft", "Pressure cooked savory porridge", 1, "Servings"),
                FoodVariety("Upma", "Roasted semolina (rava), mustard, curry leaves, ginger, onions", "Simmered savoury semolina dish", 1, "Servings"),
                FoodVariety("Poori", "Whole wheat flour dough rolled into discs", "Deep fried puffed golden flatbread", 2, "Pieces"),
                FoodVariety("Parotta", "Multi-layered flaky maida dough rolled with oil/ghee", "Tawa roasted layered flaky bread", 2, "Pieces"),
                FoodVariety("Bread", "Whole wheat / multi-grain bread slices, butter", "Fresh or lightly toasted bread slices", 2, "Slices"),
                FoodVariety("Eggs", "Whole fresh farm eggs, salt, pepper", "Boiled / poached / scrambled / omelette", 2, "Pieces"),
                FoodVariety("Chicken", "Skinless chicken cuts, marinade, herbs", "Curried / grilled / roasted", 1, "Portions"),
                FoodVariety("Fish", "Fresh fish steaks or fillets, turmeric, chilli paste", "Pan fried / curried / tawa seared", 1, "Portions"),
                FoodVariety("Fish 65", "Boneless fish cubes marinated in 65 spice blend, curry leaves", "Crispy shallow / deep fried", 1, "Portions"),
                FoodVariety("Chicken 65", "Bite-sized chicken pieces marinated in ginger, garlic, red chilli, curd", "Deep-fried spicy chicken morsels", 1, "Portions"),
                FoodVariety("Chicken Lollipop", "Frenched chicken winglets tossed in fiery Indo-Chinese sauce", "Deep fried crispy winglets", 4, "Pieces"),
                FoodVariety("Dal", "Yellow toor / moong lentils, tomatoes, cumin-garlic tadka", "Simmered spiced lentil curry", 1, "Servings"),
                FoodVariety("Sambar", "Lentil soup with tamarind, sambar masala powder, drumstick, shallots", "Boiled and tempered South Indian lentil stew", 1, "Servings"),
                FoodVariety("Chutney", "Coconut / tomato / mint-coriander ground with green chillies and roasted gram", "Fresh ground condiment with mustard tadka", 1, "Servings"),
                FoodVariety("Vegetable Curry", "Assorted seasonal vegetables simmered in aromatic spiced onion-tomato gravy", "Homestyle simmered vegetable curry", 1, "Servings"),
                FoodVariety("Other Custom Foods", "User specified wholesome home-cooked or restaurant preparation", "Homestyle preparation", 1, "Portions")
            )
        )
    )

    fun getAllCategories(): List<FoodCategory> = CATEGORIES

    fun getCategory(id: String): FoodCategory? = CATEGORIES.firstOrNull {
        it.id.equals(id, ignoreCase = true) ||
        (it.id == "RICE_AND_OTHER" && (id.equals("RICE", ignoreCase = true) || id.equals("OTHER", ignoreCase = true) || id.contains("RICE", ignoreCase = true)))
    }

    fun findVariety(name: String): Pair<FoodCategory, FoodVariety>? {
        val clean = name.trim().lowercase(Locale.US)
        for (cat in CATEGORIES) {
            for (v in cat.varieties) {
                if (v.name.lowercase(Locale.US) == clean) {
                    return Pair(cat, v)
                }
            }
        }
        return null
    }

    fun isCountable(dishName: String, categoryId: String? = null): Boolean {
        val lower = dishName.lowercase(Locale.US)
        if (lower.contains("dosa") || lower.contains("idli") || lower.contains("chapathi") ||
            lower.contains("chapati") || lower.contains("roti") || lower.contains("phulka") ||
            lower.contains("naan") || lower.contains("sandwich") || lower.contains("poori") ||
            lower.contains("parotta") || lower.contains("egg") || lower.contains("bread") ||
            lower.contains("lollipop")) {
            return true
        }
        if (!categoryId.isNullOrBlank()) {
            val cat = getCategory(categoryId)
            if (cat != null) return cat.classification == Classification.COUNTABLE
        }
        val match = findVariety(dishName)
        if (match != null) return match.first.classification == Classification.COUNTABLE
        return false
    }

    /**
     * Search across categories and varieties with query string.
     */
    fun searchDishes(query: String): List<Pair<FoodCategory, FoodVariety>> {
        val q = query.trim().lowercase(Locale.US)
        val results = mutableListOf<Pair<FoodCategory, FoodVariety>>()
        for (cat in CATEGORIES) {
            for (v in cat.varieties) {
                if (q.isBlank() || v.name.lowercase(Locale.US).contains(q) || cat.displayName.lowercase(Locale.US).contains(q)) {
                    results.add(Pair(cat, v))
                }
            }
        }
        return results
    }

    /**
     * Backward-compatible simple list for legacy callers.
     */
    fun suggestionsFor(mealSlot: String): List<String> {
        return CATEGORIES.flatMap { it.varieties.map { v -> v.name } }
    }
}
