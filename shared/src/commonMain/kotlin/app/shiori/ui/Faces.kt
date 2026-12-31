package app.shiori.ui

import androidx.compose.runtime.Composable
import app.shiori.data.Person
import org.jetbrains.compose.resources.DrawableResource
import app.shiori.res.*

/** Built-in profile pictures, from Microsoft's Fluent Emoji (MIT licence). Names are saved in profiles: do not rename them. */
enum class Face(val label: String, val image: DrawableResource, val colour: Long, val animal: Boolean) {
    Fox("Fox", Res.drawable.face_fox, 0xFFFFD8A8, animal = true),
    Cat("Cat", Res.drawable.face_cat_face, 0xFFB5E3FF, animal = true),
    Panda("Panda", Res.drawable.face_panda, 0xFFC3F0C8, animal = true),
    Penguin("Penguin", Res.drawable.face_penguin, 0xFFFFE08A, animal = true),
    Tiger("Tiger", Res.drawable.face_tiger_face, 0xFFA7E8E0, animal = true),
    Rabbit("Rabbit", Res.drawable.face_rabbit_face, 0xFFD9C8FF, animal = true),
    Dog("Dog", Res.drawable.face_dog_face, 0xFFFFB8C6, animal = true),
    Koala("Koala", Res.drawable.face_koala, 0xFFFFD3E2, animal = true),
    Frog("Frog", Res.drawable.face_frog, 0xFFFFF0A0, animal = true),
    Owl("Owl", Res.drawable.face_owl, 0xFFBFD6FF, animal = true),
    Unicorn("Unicorn", Res.drawable.face_unicorn, 0xFFC9F2E4, animal = true),
    Bear("Bear", Res.drawable.face_bear, 0xFFFFC9B0, animal = true),
    Octopus("Octopus", Res.drawable.face_octopus, 0xFFBDEBFF, animal = true),
    Monkey("Monkey", Res.drawable.face_monkey_face, 0xFFD6F0A8, animal = true),
    Lion("Lion", Res.drawable.face_lion, 0xFFB9D0FF, animal = true),
    Hamster("Hamster", Res.drawable.face_hamster, 0xFFCDBBFF, animal = true),
    Ninja("Ninja", Res.drawable.face_ninja, 0xFFFFB3A7, animal = false),
    Astronaut("Astronaut", Res.drawable.face_woman_astronaut, 0xFF9FA8FF, animal = false),
    Wizard("Wizard", Res.drawable.face_man_mage, 0xFFFFE08A, animal = false),
    Hero("Hero", Res.drawable.face_woman_superhero, 0xFFA5EBD2, animal = false),
    Elf("Elf", Res.drawable.face_woman_elf, 0xFFFFC4DD, animal = false),
    Detective("Detective", Res.drawable.face_man_detective, 0xFFBFE3A8, animal = false),
    Artist("Artist", Res.drawable.face_man_artist, 0xFFFFD08F, animal = false),
    Singer("Singer", Res.drawable.face_woman_singer, 0xFFB8D8FF, animal = false),
    Friend("Friend", Res.drawable.face_person, 0xFFFFE59A, animal = false),
    Beard("Beard", Res.drawable.face_man_beard, 0xFFA9E3EE, animal = false),
    Redhead("Redhead", Res.drawable.face_woman_red_hair, 0xFFC6EFC0, animal = false),
    Curls("Curls", Res.drawable.face_man_curly_hair, 0xFFFFC2A3, animal = false),
    Woman("Woman", Res.drawable.face_woman, 0xFFD5C4FF, animal = false),
    Granny("Granny", Res.drawable.face_old_woman, 0xFFB5EBDD, animal = false),
    Girl("Girl", Res.drawable.face_girl, 0xFFFFDF9E, animal = false),
    Boy("Boy", Res.drawable.face_boy, 0xFFF9BEDA, animal = false),
    ;

    val picture get() = Person.FACE + name

    companion object {
        /** Null when [picture] is a photo or poster. Everyone starts as the fox. */
        fun of(picture: String?): Face? = if (picture == null) Fox
            else if (picture.startsWith(Person.FACE)) entries.find { it.picture == picture } ?: Fox else null
    }
}

/** Opens the photos on this device. Gives a small square JPEG, or null if the file is not a usable picture. */
@Composable
expect fun rememberPhotoPicker(onPicked: (ByteArray?) -> Unit): () -> Unit

/** Side of a profile photo in pixels. It is stored inside the profile, so it is kept small. */
const val PHOTO = 384
