package com.example.chatgpt_mealplanner.core.ai.provider

import com.example.chatgpt_mealplanner.contract.AiToolId
import com.example.chatgpt_mealplanner.core.model.MealType
import com.example.chatgpt_mealplanner.core.model.QuantityUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The JSON Schema of each tool's input, as the model sees it. Units and meal types are listed as
 * choices, and the app's own checks catch anything else.
 *
 * Tools aren't strict. Tried live on 2026-11-09 with Haiku 5.5: strict recipe tools came back with
 * empty or "placeholder" steps and "150 GRAM" in the method, and the API also caps strict tools
 * at 20 and 24 optional fields in total.
 */
internal object ToolSchemas {

    /** The tool's input properties. */
    fun properties(tool: AiToolId): JsonObject = buildJsonObject {
        when (tool) {
            AiToolId.ADD_PLANNED_MEAL,
            AiToolId.OFFER_ADD_PLANNED_MEAL -> {
                string("title", "Meal title (e.g. Shakshuka)")
                string("date", "Date in YYYY-MM-DD format (e.g. 2026-09-30)")
                choice("mealType", "Meal type", MealType.entries.map { it.name })
                number("servings", "Number of servings (default 2)")
                if (tool == AiToolId.OFFER_ADD_PLANNED_MEAL) {
                    number("batchPortions", "Only when an ingredient cannot sensibly be scaled down to servings (a kit or packet made for 4, a whole tin) and the recipe therefore makes more than the household eats now: the total portions it makes. The app uses the extra portions on later days or freezes them. Leave out when the recipe makes exactly servings")
                    choice("extrasPlan", "What to do with extra portions (batchPortions above servings). PLAN_DAYS (the default) puts them on the next free dinners of the user's plan; FREEZE freezes them. Use FREEZE only when the user asks for it", listOf("PLAN_DAYS", "FREEZE"))
                    string("replacesMealId", "Only when editing a meal that is already planned (scaling it to different servings, changing ingredients or method): its id from upcomingPlannedMeals. Saving the card then updates that meal in place, keeping its day and slot, and re-plans its leftover days. Never use for a cooked meal. Leave out for a new meal")
                    putJsonObject("extraDates") {
                        put("type", "array")
                        put("description", "Only when the user asks for the extra portions to go on particular days: those dinner dates as YYYY-MM-DD")
                        putJsonObject("items") { put("type", "string") }
                    }
                    number("prepMinutes", "Honest preparation time in minutes")
                    number("cookMinutes", "Honest cooking time in minutes")
                    number("calories", "Estimated kcal per portion eaten (one serving, not the whole batch)")
                    number("carbsG", "Estimated carbohydrate in grams per portion")
                    number("sugarsG", "Estimated sugars in grams per portion, part of the carbohydrate")
                    number("proteinG", "Estimated protein in grams per portion")
                    number("fatG", "Estimated fat in grams per portion")
                    number("fibreG", "Estimated fibre in grams per portion")
                    string("whyThisSuits", "One short, specific reason this recipe suits this user today")
                    putJsonObject("worthAdding") {
                        put("type", "array")
                        put("description", "1 to 3 optional extras the household doesn't have that would clearly lift this dish, each as the item and what it adds, such as \"Fresh mint: brightens the yoghurt sauce\". Not part of the recipe, and not added to the shopping list")
                        putJsonObject("items") { put("type", "string") }
                    }
                    string("basedOn", "Only if the recipe is adapted from a web page you searched: the site name and the page URL, such as \"BBC Good Food: https://...\"")
                    putJsonObject("equipment") {
                        put("type", "array")
                        put("description", "Pans, trays and tools needed")
                        putJsonObject("items") { put("type", "string") }
                    }
                    steps("Every method stage, in the order it happens")
                    putJsonObject("parts") {
                        put("type", "array")
                        put("description", "Only for a bigger meal made of separate dishes or components that each deserve their own recipe and can be made on their own, such as the meat, roast potatoes and Yorkshire puddings of a roast, or the sauces of a lasagne. Each part carries its own ingredients and method; the top-level ingredients and steps then cover only what is left (gravy, simple vegetables, putting it together and serving) and must not repeat the parts'. Leave out for an ordinary single dish")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties") {
                                string("title", "The part's name, such as Yorkshire puddings")
                                number("daysAhead", "How many days before the meal to make it: 0 (the same day) unless it really keeps and the user wants to get ahead")
                                number("prepMinutes", "Preparation time in minutes")
                                number("cookMinutes", "Cooking time in minutes")
                                ingredients("This part's ingredients, in amounts for the same servings as the meal")
                                steps("This part's method, in order")
                            }
                            putJsonArray("required") { add("title"); add("ingredients"); add("steps") }
                        }
                    }
                } else {
                    string("instructions", "Complete step-by-step cooking instructions for the recipe")
                }
                ingredients("List of required ingredients for the meal")
            }
            AiToolId.GET_INVENTORY_FOR_INGREDIENT -> {
                string("canonicalIngredientId", "Canonical ingredient ID (e.g. ING_MILK)")
                string("searchQuery", "Ingredient search query term")
            }
            AiToolId.GET_MEAL_DETAILS,
            AiToolId.CANCEL_PLANNED_MEAL,
            AiToolId.RESTORE_MEAL_TO_PLANNED,
            AiToolId.PREPARE_MARK_MEAL_COOKED -> string("mealId", "Target meal ID")
            AiToolId.GET_RETAIL_ITEM_OPTIONS -> string("requirementId", "Shopping requirement ID")
            AiToolId.SEARCH_RETAIL_PRODUCTS -> {
                string("query", "Product term to search for, without retailer name (e.g. milk)")
                string("retailerFilter", "Optional retailer ID filter: ASDA, ICELAND, ALDI, TESCO, MORRISONS, SAINSBURYS, or LIDL")
            }
            AiToolId.MOVE_PLANNED_MEAL -> {
                string("mealId", "Target meal ID")
                string("newDate", "New date in YYYY-MM-DD format")
            }
            AiToolId.MARK_INVENTORY_LOT_OUT -> string("itemId", "Target inventory lot item ID")
            AiToolId.MARK_ALL_INVENTORY_FOR_CANONICAL_INGREDIENT_OUT -> string("canonicalIngredientId", "Canonical ingredient ID (e.g. ING_MILK)")
            AiToolId.ADJUST_INVENTORY_QUANTITY,
            AiToolId.RESOLVE_INVENTORY_LOT_UNCERTAINTY -> {
                string("itemId", "Target inventory lot item ID")
                number("newQuantity", "New physical quantity")
            }
            AiToolId.ADD_MANUAL_SHOPPING_ITEM -> {
                string("displayName", "Display name of manual item")
                number("quantity", "Optional required quantity")
                choice("unit", "Optional unit", QuantityUnit.entries.map { it.name })
            }
            AiToolId.ADJUST_LEFTOVER_PORTIONS -> {
                string("leftoverId", "Leftover id from get_available_leftovers")
                string("name", "Leftover name, when the id is not known")
                number("portions", "New total portions remaining (0 or more)")
            }
            AiToolId.SET_STAPLE_STATUS -> {
                string("itemId", "Optional specific inventory item ID")
                string("searchQuery", "Optional item search query or display name")
                boolean("isStaple", "True to mark as staple, false to remove staple status")
            }
            AiToolId.DELETE_INVENTORY_ITEM -> {
                string("itemId", "Optional specific inventory item ID")
                string("searchQuery", "Optional item search query")
            }
            AiToolId.DELETE_ALL_INVENTORY -> boolean("confirmBulkDelete", "Explicit confirmation flag for bulk delete")
            AiToolId.REQUEST_KIT_PACKET -> string("kitName", "The item's name exactly as it appears in the household's inventory (a kit, or any item you don't recognise)")
            AiToolId.FETCH_RECIPE_PAGE -> string("url", "The web address the user gave you")
            AiToolId.GET_SAVED_RECIPE -> string("title", "The recipe's title exactly as listed in savedRecipes")
            AiToolId.OFFER_DRINK_RECIPE -> {
                string("title", "The drink's name")
                choice("drinkType", "COCKTAIL for anything with alcohol served as a cocktail, and mocktails; otherwise OTHER", listOf("COCKTAIL", "OTHER"))
                number("servings", "How many drinks it makes (default 1)")
                putJsonObject("ingredients") {
                    put("type", "array")
                    put("description", "Each ingredient with its amount first. Cocktails measure liquids in oz, such as \"2 oz white rum\"; other drinks in ml, such as \"200 ml milk\"")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("steps") {
                    put("type", "array")
                    put("description", "Each step of making it, in order")
                    putJsonObject("items") { put("type", "string") }
                }
                string("glass", "The glass or cup to serve it in")
                string("garnish", "The garnish, if any")
            }
            AiToolId.SAVE_RECIPE -> {
                choice("category", "DRINK for a drink or cocktail, otherwise FOOD", listOf("FOOD", "DRINK"))
                string("title", "The recipe's title")
                number("servings", "How many people the recipe serves as written; leave out if it doesn't say")
                string("recipeText", "The whole recipe as plain text: an Ingredients list with every amount as written, then a Method with every step, including times, temperatures and heat levels")
                choice("source", "Where the recipe came from", listOf("URL", "PHOTO", "USER"))
                string("sourceNote", "For URL, the page address; for PHOTO, the book name and page if known; otherwise leave out")
            }
            AiToolId.SAVE_KIT_INSTRUCTIONS -> {
                string("kitName", "The item's name exactly as it appears in the household's inventory, such as \"Old El Paso Fajita Kit\" or an item you did not recognise")
                string("instructions", "For a kit: what is in it, what else the packet says to add (with amounts), and the cooking steps with times, as the packet gives them. For any other item: what it is, its ingredients as the label lists them, allergens, and how it is used")
                choice("source", "Where the instructions came from", listOf("PHOTO", "WEB", "USER"))
                string("sourceNote", "For WEB, the page URL the instructions came from; otherwise leave out")
            }
            else -> {
                // Read tools without arguments have no properties.
            }
        }
    }

    fun required(tool: AiToolId): List<String> = when (tool) {
        AiToolId.ADD_PLANNED_MEAL -> listOf("title", "servings", "ingredients", "instructions")
        AiToolId.OFFER_ADD_PLANNED_MEAL -> listOf("title", "servings", "ingredients", "steps")
        AiToolId.SAVE_KIT_INSTRUCTIONS -> listOf("kitName", "instructions", "source")
        AiToolId.REQUEST_KIT_PACKET -> listOf("kitName")
        AiToolId.FETCH_RECIPE_PAGE -> listOf("url")
        AiToolId.GET_SAVED_RECIPE -> listOf("title")
        AiToolId.OFFER_DRINK_RECIPE -> listOf("title", "drinkType", "ingredients", "steps")
        AiToolId.SAVE_RECIPE -> listOf("title", "recipeText", "source")
        else -> emptyList()
    }

    private fun JsonObjectBuilder.string(name: String, description: String) = field(name, "string", description)
    private fun JsonObjectBuilder.number(name: String, description: String) = field(name, "number", description)
    private fun JsonObjectBuilder.boolean(name: String, description: String) = field(name, "boolean", description)

    private fun JsonObjectBuilder.choice(name: String, description: String, values: List<String>) {
        putJsonObject(name) {
            put("type", "string")
            put("description", description)
            putJsonArray("enum") { values.forEach { add(it) } }
        }
    }

    private fun JsonObjectBuilder.steps(description: String) {
        putJsonObject("steps") {
            put("type", "array")
            put("description", description)
            put("minItems", 1)
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    string("instruction", "One stage, with heat or oven temperature, time and how to tell it is ready")
                    number("durationMinutes", "Minutes this stage takes")
                }
                putJsonArray("required") { add("instruction") }
            }
        }
    }

    private fun JsonObjectBuilder.ingredients(description: String) {
        putJsonObject("ingredients") {
            put("type", "array")
            put("description", description)
            put("minItems", 1)
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    string("displayName", "Ingredient display name")
                    number("quantity", "Quantity needed")
                    choice("unit", "Use the unit the pantry records the item in. Otherwise UNIT for foods bought by the item (onions, eggs, lemons, buns), and GRAM or MILLILITRE for everything else, including meat, fish and small amounts, not spoons", QuantityUnit.entries.map { it.name })
                    string("measure", "Kitchen measure for small amounts, such as 1 tsp, matching the method")
                    boolean("optional", "True if the dish works without it")
                    string("substitute", "A good swap if there is one")
                    string("canonicalIngredientId", "Optional canonical ingredient ID")
                }
                putJsonArray("required") {
                    add("displayName")
                    add("quantity")
                    add("unit")
                }
            }
        }
    }

    private fun JsonObjectBuilder.field(name: String, type: String, description: String) {
        putJsonObject(name) {
            put("type", type)
            put("description", description)
        }
    }
}
