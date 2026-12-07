# All 113 full IMDb queries

Times are milliseconds in first-pass / retained-1 / retained-2 order. JVM retained seeds are 397 and 396. The winner and gap use the arithmetic mean of the two retained measurements. Each displayed result matched on both engines in all three passes. An empty relation is shown as <code>()</code>. [Separate values and full-precision timings](comparison.csv) · [Jolt raw observations](jolt-rows.ednl) · [JVM raw observations](jvm-rows.ednl)

| Query | Actual rows on both engines | Immutable Jolt (ms) | JVM (ms) | Faster | Gap (ms) |
|---|---|---:|---:|---|---:|
| q-1a | <code>(["(A Warner Bros.-First National Picture) (presents)" "A Clockwork Orange" 1934])</code> | 7.88 / 5.39 / 5.27 | 18.32 / 54.94 / 9.77 | Jolt | 27.02 |
| q-1b | <code>(["(Set Decoration Rentals) (uncredited)" "Disaster Movie" 2008])</code> | 4.78 / 4.41 / 4.31 | 10.77 / 18.16 / 6.24 | Jolt | 7.84 |
| q-1c | <code>(["(co-production)" "Intouchables" 2011])</code> | 4.72 / 4.54 / 4.54 | 11.55 / 12.19 / 6.30 | Jolt | 4.70 |
| q-1d | <code>(["(Set Decoration Rentals) (uncredited)" "Disaster Movie" 2004])</code> | 4.72 / 4.79 / 4.51 | 6.60 / 9.89 / 4.42 | Jolt | 2.50 |
| q-2a | <code>(["'Doc'"])</code> | 26.99 / 27.21 / 27.21 | 77.68 / 200.27 / 96.24 | Jolt | 121.04 |
| q-2b | <code>(["'Doc'"])</code> | 25.91 / 25.70 / 25.23 | 33.11 / 32.45 / 33.68 | Jolt | 7.60 |
| q-2c | <code>()</code> | 7.83 / 7.26 / 7.27 | 4.83 / 4.24 / 5.88 | JVM | 2.20 |
| q-2d | <code>(["&amp; Teller"])</code> | 31.64 / 30.14 / 30.43 | 100.12 / 35.25 / 38.04 | Jolt | 6.36 |
| q-3a | <code>(["2 Days in New York"])</code> | 432.53 / 71.04 / 71.15 | 110.22 / 121.82 / 108.16 | Jolt | 43.90 |
| q-3b | <code>(["300: Rise of an Empire"])</code> | 66.61 / 66.21 / 66.07 | 23.82 / 25.60 / 21.51 | JVM | 42.58 |
| q-3c | <code>(["&amp; Teller 2"])</code> | 371.00 / 84.12 / 83.09 | 199.52 / 205.29 / 205.44 | Jolt | 121.76 |
| q-4a | <code>(["5.1" "&amp; Teller 2"])</code> | 34.09 / 33.82 / 32.58 | 27.12 / 31.80 / 25.65 | JVM | 4.47 |
| q-4b | <code>(["9.1" "Batman: Arkham City"])</code> | 16.65 / 17.16 / 16.84 | 10.87 / 12.89 / 27.66 | Jolt | 3.28 |
| q-4c | <code>(["2.1" "&amp; Teller 2"])</code> | 29.54 / 30.09 / 28.86 | 28.69 / 34.70 / 31.85 | Jolt | 3.80 |
| q-5a | <code>()</code> | 11.15 / 7.29 / 7.20 | 87.52 / 90.17 / 87.88 | Jolt | 81.78 |
| q-5b | <code>()</code> | 7.79 / 7.94 / 7.76 | 27.27 / 31.59 / 31.08 | Jolt | 23.48 |
| q-5c | <code>(["11,830,420"])</code> | 110.18 / 70.49 / 70.32 | 166.55 / 189.28 / 191.55 | Jolt | 120.01 |
| q-6a | <code>(["Downey Jr., Robert" "Iron Man 3"])</code> | 16.28 / 16.21 / 16.30 | 228.14 / 201.38 / 174.71 | Jolt | 171.79 |
| q-6b | <code>(["based-on-comic" "Downey Jr., Robert" "The Avengers 2"])</code> | 24.36 / 23.82 / 24.26 | 38.80 / 36.34 / 34.49 | Jolt | 11.37 |
| q-6c | <code>(["Downey Jr., Robert" "The Avengers 2"])</code> | 4.27 / 4.23 / 4.28 | 5.74 / 5.47 / 5.55 | Jolt | 1.25 |
| q-6d | <code>(["based-on-comic" "Downey Jr., Robert" "2008 MTV Movie Awards"])</code> | 223.90 / 145.89 / 145.26 | 1384.28 / 1112.77 / 1158.45 | Jolt | 990.04 |
| q-6e | <code>(["Downey Jr., Robert" "Iron Man 3"])</code> | 16.28 / 16.00 / 16.30 | 10.22 / 9.50 / 19.32 | JVM | 1.74 |
| q-6f | <code>(["based-on-comic" "\"Steff\", Stefanie Oxmann Mcgaha" "&amp; Teller 2"])</code> | 224.54 / 226.05 / 225.14 | 1790.83 / 1701.33 / 2074.86 | Jolt | 1662.50 |
| q-7a | <code>(["Antonioni, Michelangelo" "Dressed to Kill"])</code> | 528.03 / 10.55 / 10.59 | 439.44 / 468.11 / 465.11 | Jolt | 456.04 |
| q-7b | <code>(["De Palma, Brian" "Dressed to Kill"])</code> | 32.88 / 33.05 / 32.68 | 65.48 / 60.49 / 62.57 | Jolt | 28.67 |
| q-7c | <code>(["50 Cent" "\"Boo\" Arnold was born Earl Arnold in Hattiesburg, Mississippi in 1966. His father gave him the nickname 'Boo' early in life and it stuck through grade school, high school, and college. He is still known as \"Boo\" to family and friends.  Raised in central Texas, Arnold played baseball at Texas Tech University where he graduated with a BA in Advertising and Marketing. While at Texas Tech he was also a member of the Texas Epsilon chapter of Phi Delta Theta fraternity. After college he worked with Young Life, an outreach to high school students, in San Antonio, Texas.  While with Young Life Arnold began taking extension courses through Fuller Theological Seminary and ultimately went full-time to Gordon-Conwell Theological Seminary in Boston, Massachusetts. At Gordon-Conwell he completed a Master's Degree in Divinity studying Theology, Philosophy, Church History, Biblical Languages (Hebrew &amp; Greek), and Exegetical Methods. Following seminary he was involved with reconciliation efforts in the former Yugoslavia shortly after the war ended there in1995.  Arnold started acting in his early thirties in Texas. After an encouraging visit to Los Angeles where he spent time with childhood friend George Eads (of CSI Las Vegas) he decided to move to Los Angeles in 2001 to pursue acting full-time. While in Los Angeles he has studied acting with Judith Weston at Judith Weston Studio for Actors and Directors.  Arnold's acting career has been one of steady development, booking co-star and guest-star roles in nighttime television. He guest-starred opposite of Jane Seymour on the night time television drama Justice. He played the lead, Michael Hollister, in the film The Seer, written and directed by Patrick Masset (Friday Night Lights).  He was nominated Best Actor in the168 Film Festival for the role of Phil Stevens in the short-film Useless. In Useless he played a US Marshal who must choose between mercy and justice as he confronts the man who murdered his father. Arnold's performance in Useless confirmed his ability to carry lead roles, and he continues to work toward solidifying himself as a male lead in film and television.  Arnold married fellow Texan Stacy Rudd of San Antonio in 2003 and they are now raising their three children in the Los Angeles area."])</code> | 195.80 / 168.76 / 166.98 | 1763.12 / 1603.69 / 1601.77 | Jolt | 1434.86 |
| q-8a | <code>(["Chambers, Linda" ".hack//Quantum"])</code> | 76.29 / 74.37 / 74.23 | 211.09 / 105.14 / 109.62 | Jolt | 33.08 |
| q-8b | <code>(["Chambers, Linda" "Dragon Ball Z: Shin Budokai"])</code> | 65.65 / 68.34 / 67.19 | 11.35 / 11.87 / 12.18 | JVM | 55.74 |
| q-8c | <code>(["\"A.J.\"" "#1 Cheerleader Camp"])</code> | 108.80 / 106.44 / 105.34 | 11.16 / 9.07 / 7.99 | JVM | 97.36 |
| q-8d | <code>(["\"Jenny from the Block\"" "#1 Cheerleader Camp"])</code> | 52.39 / 53.16 / 51.33 | 495.54 / 368.19 / 302.92 | Jolt | 283.31 |
| q-9a | <code>(["AJ" "Airport Announcer" "Blue Harvest"])</code> | 105.56 / 98.80 / 99.54 | 271.81 / 243.00 / 223.16 | Jolt | 133.91 |
| q-9b | <code>(["AJ" "Airport Announcer" "Bassett, Angela" "Blue Harvest"])</code> | 84.11 / 86.20 / 85.42 | 102.88 / 152.47 / 146.37 | Jolt | 63.61 |
| q-9c | <code>(["'Annette'" "2nd Balladeer" "Alborg, Ana Esther" "(1975-01-20)"])</code> | 96.07 / 96.27 / 95.64 | 135.97 / 182.56 / 130.85 | Jolt | 60.75 |
| q-9d | <code>(["!!!, Toy" "\"Cockamamie's\" Salesgirl" "Aaron, Caroline" "$15,000.00 Error"])</code> | 102.37 / 103.22 / 101.39 | 1067.45 / 866.42 / 867.49 | Jolt | 764.65 |
| q-10a | <code>(["Actor" "12 Rounds"])</code> | 989.03 / 117.67 / 117.81 | 1241.93 / 990.30 / 1068.99 | Jolt | 911.90 |
| q-10b | <code>()</code> | 81.31 / 79.50 / 79.53 | 561.82 / 135.85 / 110.21 | Jolt | 43.51 |
| q-10c | <code>(["Himself" "Evil Eyes: Behind the Scenes"])</code> | 922.65 / 178.52 / 177.99 | 789.42 / 658.59 / 670.87 | Jolt | 486.48 |
| q-11a | <code>(["Churchill Films" "followed by" "Batman Beyond"])</code> | 72.67 / 11.48 / 11.51 | 381.96 / 56.45 / 137.68 | Jolt | 85.56 |
| q-11b | <code>(["Filmlance International AB" "follows" "The Money Man"])</code> | 11.14 / 10.63 / 10.56 | 84.28 / 38.96 / 33.90 | Jolt | 25.83 |
| q-11c | <code>(["20th Century Fox Home Entertainment" "(1997-2002) (worldwide) (all media)" "24"])</code> | 21.02 / 16.18 / 16.38 | 240.86 / 94.72 / 257.58 | Jolt | 159.87 |
| q-11d | <code>(["13th Street" "(1954) (UK) (TV)" "...denn sie wissen nicht, was sie tun"])</code> | 29.35 / 15.52 / 15.72 | 36.15 / 26.36 / 103.92 | Jolt | 49.51 |
| q-12a | <code>(["10th Grade Reunion Films" "8.1" "3:20"])</code> | 363.94 / 37.30 / 37.31 | 641.63 / 178.62 / 426.15 | Jolt | 265.08 |
| q-12b | <code>(["$10,000" "Birdemic: Shock and Terror"])</code> | 27.40 / 18.46 / 18.80 | 691.41 / 269.02 / 289.28 | Jolt | 260.52 |
| q-12c | <code>(["\"Oh That Gus!\"" "7.1" "$1.11"])</code> | 171.47 / 50.23 / 50.22 | 407.41 / 204.49 / 233.17 | Jolt | 168.61 |
| q-13a | <code>(["Afghanistan:24 June 2012" "1.0" "&amp;Me"])</code> | 224.42 / 66.63 / 66.30 | 1601.06 / 1355.20 / 1316.88 | Jolt | 1269.58 |
| q-13b | <code>(["501audio" "1.8" "5 Time Champion"])</code> | 59.48 / 51.13 / 51.41 | 266.35 / 236.61 / 297.99 | Jolt | 216.03 |
| q-13c | <code>(["DL Sites" "1.8" "Champion"])</code> | 52.66 / 48.76 / 49.28 | 31.52 / 22.71 / 27.77 | JVM | 23.79 |
| q-13d | <code>(["\"O\" Films" "1.0" "#54 Meets #47"])</code> | 74.65 / 71.43 / 71.64 | 960.70 / 1004.65 / 936.62 | Jolt | 899.10 |
| q-14a | <code>(["1.0" "$lowdown"])</code> | 71.62 / 33.20 / 33.68 | 230.35 / 104.71 / 217.23 | Jolt | 127.53 |
| q-14b | <code>(["6.4" "Of Dolls and Murder"])</code> | 39.67 / 35.41 / 36.37 | 52.05 / 41.77 / 42.38 | Jolt | 6.19 |
| q-14c | <code>(["1.0" "$lowdown"])</code> | 86.64 / 45.96 / 45.54 | 293.59 / 398.15 / 286.02 | Jolt | 296.33 |
| q-15a | <code>(["USA:1 June 2007" "Battlestar Galactica: The Resistance"])</code> | 165.16 / 34.86 / 34.48 | 419.38 / 458.69 / 441.89 | Jolt | 415.62 |
| q-15b | <code>(["USA:27 April 2007" "RoboCop vs Terminator"])</code> | 76.03 / 20.73 / 20.77 | 85.76 / 113.37 / 68.00 | Jolt | 69.93 |
| q-15c | <code>(["USA:1 April 2003" "24: Day Six - Debrief"])</code> | 36.64 / 35.38 / 35.67 | 72.85 / 63.65 / 68.44 | Jolt | 30.52 |
| q-15d | <code>(["(Not So) Instant Photo" "06/05"])</code> | 78.18 / 51.32 / 51.83 | 204.61 / 229.50 / 184.74 | Jolt | 155.54 |
| q-16a | <code>(["Adams, Stan" "Carol Burnett vs. Anthony Perkins"])</code> | 404.53 / 33.22 / 33.27 | 264.33 / 194.48 / 294.91 | Jolt | 211.45 |
| q-16b | <code>(["!!!, Toy" "&amp; Teller"])</code> | 710.16 / 222.09 / 222.04 | 2457.83 / 2299.47 / 2082.50 | Jolt | 1968.92 |
| q-16c | <code>(["\"Brooklyn\" Tony Danza" "(#1.5)"])</code> | 194.64 / 194.54 / 193.76 | 233.48 / 205.59 / 212.23 | Jolt | 14.76 |
| q-16d | <code>(["\"Brooklyn\" Tony Danza" "(#1.5)"])</code> | 194.56 / 192.84 / 192.41 | 128.41 / 136.92 / 127.63 | JVM | 60.35 |
| q-17a | <code>(["B, Khaz"])</code> | 558.33 / 240.18 / 241.22 | 1167.71 / 1012.69 / 991.43 | Jolt | 761.37 |
| q-17b | <code>(["Z'Dar, Robert"])</code> | 230.70 / 228.78 / 229.76 | 296.04 / 451.85 / 402.57 | Jolt | 197.94 |
| q-17c | <code>(["X'Volaitis, John"])</code> | 202.33 / 197.04 / 197.44 | 24.09 / 26.00 / 26.91 | JVM | 170.79 |
| q-17d | <code>(["Abrahamsson, Bertil"])</code> | 233.25 / 234.95 / 233.86 | 1311.24 / 1548.16 / 1458.81 | Jolt | 1269.08 |
| q-17e | <code>(["$hort, Too"])</code> | 252.04 / 254.48 / 252.09 | 4.82 / 4.16 / 3.47 | JVM | 249.47 |
| q-17f | <code>(["'El Galgo PornoStar', Blanquito"])</code> | 261.78 / 266.42 / 263.43 | 414.18 / 452.01 / 480.63 | Jolt | 201.40 |
| q-18a | <code>(["$1,000" "10" "40 Days and 40 Nights"])</code> | 415.45 / 210.92 / 210.68 | 410.68 / 508.51 / 589.83 | Jolt | 338.38 |
| q-18b | <code>(["Horror" "8.1" "Agorable"])</code> | 245.07 / 187.35 / 187.21 | 521.65 / 485.05 / 668.87 | Jolt | 389.68 |
| q-18c | <code>(["Action" "10" "#PostModem"])</code> | 602.84 / 264.04 / 263.54 | 738.92 / 729.72 / 682.00 | Jolt | 442.07 |
| q-19a | <code>(["Angeline, Moriah" "Blue Harvest"])</code> | 322.06 / 238.91 / 238.79 | 406.41 / 295.79 / 306.10 | Jolt | 62.09 |
| q-19b | <code>(["Jolie, Angelina" "Kung Fu Panda"])</code> | 154.08 / 150.20 / 148.94 | 145.22 / 129.16 / 228.23 | Jolt | 29.13 |
| q-19c | <code>(["Alborg, Ana Esther" ".hack//Akusei heni vol. 2"])</code> | 239.02 / 239.62 / 237.48 | 510.94 / 304.19 / 492.81 | Jolt | 159.95 |
| q-19d | <code>(["Aaron, Caroline" "$9.99"])</code> | 132.24 / 128.56 / 127.62 | 2024.53 / 430.98 / 485.90 | Jolt | 330.35 |
| q-20a | <code>(["Disaster Movie"])</code> | 604.31 / 255.35 / 258.68 | 1824.28 / 1838.28 / 1660.83 | Jolt | 1492.54 |
| q-20b | <code>(["Iron Man"])</code> | 263.06 / 254.49 / 259.41 | 694.54 / 707.53 / 738.93 | Jolt | 466.28 |
| q-20c | <code>(["Abell, Alistair" "...And Then I..."])</code> | 326.46 / 334.14 / 329.50 | 308.35 / 384.44 / 451.19 | Jolt | 86.00 |
| q-21a | <code>(["Det Danske Filminstitut" "followed by" "Der Serienkiller - Klinge des Todes"])</code> | 122.84 / 14.08 / 14.18 | 109.27 / 108.91 / 94.51 | Jolt | 87.58 |
| q-21b | <code>(["Filmlance International AB" "followed by" "Hämndens pris"])</code> | 14.63 / 12.66 / 13.02 | 51.53 / 47.12 / 40.81 | Jolt | 31.13 |
| q-21c | <code>(["Churchill Films" "followed by" "Batman Beyond"])</code> | 14.36 / 14.17 / 14.65 | 88.47 / 91.47 / 93.05 | Jolt | 77.85 |
| q-22a | <code>(["01 Distribution" "2.1" "12 Rounds"])</code> | 74.14 / 64.72 / 63.90 | 235.98 / 309.04 / 164.15 | Jolt | 172.29 |
| q-22b | <code>(["Boll Kino Beteiligungs GmbH &amp; Co. KG" "3.0" "A Small Act"])</code> | 69.17 / 63.15 / 67.90 | 49.34 / 52.70 / 45.14 | JVM | 16.60 |
| q-22c | <code>(["01 Distribution" "1.9" "(#1.1)"])</code> | 76.97 / 65.86 / 68.86 | 483.55 / 421.40 / 345.78 | Jolt | 316.23 |
| q-22d | <code>(["01 Distribution" "1.6" "(#1.1)"])</code> | 68.12 / 63.91 / 64.24 | 118.26 / 149.81 / 124.49 | Jolt | 73.07 |
| q-23a | <code>(["movie" "The Analysts"])</code> | 30.12 / 25.09 / 24.96 | 350.48 / 355.35 / 370.13 | Jolt | 337.72 |
| q-23b | <code>(["movie" "The Big Mope"])</code> | 28.47 / 25.84 / 25.55 | 42.12 / 57.66 / 37.89 | Jolt | 22.08 |
| q-23c | <code>(["movie" "Dirt Merchant"])</code> | 34.89 / 27.09 / 27.00 | 49.42 / 52.62 / 87.16 | Jolt | 42.85 |
| q-24a | <code>(["Additional Voices" "Baker, Andrea" "Baiohazâdo 6"])</code> | 77.71 / 78.20 / 77.61 | 206.52 / 119.76 / 135.52 | Jolt | 49.74 |
| q-24b | <code>(["Tigress" "Jolie, Angelina" "Kung Fu Panda 2"])</code> | 55.50 / 53.13 / 52.85 | 20.22 / 20.51 / 21.50 | JVM | 31.98 |
| q-25a | <code>(["10" "Abdallah, Damon" "-- And Now the Screaming Starts!"])</code> | 208.56 / 208.48 / 209.25 | 239.47 / 334.98 / 347.35 | Jolt | 132.30 |
| q-25b | <code>(["138" "Campbell, Jeremiah" "Vampire Boys"])</code> | 37.54 / 36.70 / 36.56 | 19.49 / 21.80 / 21.35 | JVM | 15.06 |
| q-25c | <code>(["Action" "10" "Aakeson, Kim Fupz" "$"])</code> | 235.37 / 236.48 / 237.30 | 205.50 / 335.98 / 204.81 | Jolt | 33.50 |
| q-26a | <code>(["'Agua' Man" "7.1" "Acereda, Hermie" "3:10 to Yuma"])</code> | 191.86 / 189.47 / 190.44 | 201.34 / 163.82 / 143.81 | JVM | 36.14 |
| q-26b | <code>(["Bank Manager" "8.2" "Inception"])</code> | 30.27 / 26.50 / 26.32 | 71.09 / 65.82 / 61.55 | Jolt | 37.28 |
| q-26c | <code>(["'Agua' Man" "1.9" "12 Rounds"])</code> | 315.66 / 311.33 / 312.01 | 68.45 / 57.39 / 55.88 | JVM | 255.03 |
| q-27a | <code>(["Det Danske Filminstitut" "followed by" "Spår i mörker"])</code> | 14.46 / 14.31 / 14.37 | 24.03 / 25.78 / 29.78 | Jolt | 13.44 |
| q-27b | <code>(["Filmlance International AB" "followed by" "Vita nätter"])</code> | 12.36 / 12.33 / 12.20 | 814.06 / 915.04 / 915.90 | Jolt | 903.21 |
| q-27c | <code>(["Det Danske Filminstitut" "followed by" "Spår i mörker"])</code> | 14.56 / 14.83 / 15.00 | 24.16 / 26.39 / 33.00 | Jolt | 14.78 |
| q-28a | <code>(["01 Distribuzione" "2.9" "(#1.1)"])</code> | 50.48 / 45.23 / 43.55 | 73.63 / 83.23 / 76.66 | Jolt | 35.55 |
| q-28b | <code>(["20th Century Fox" "6.6" "(#1.1)"])</code> | 43.05 / 37.13 / 37.46 | 46.78 / 47.27 / 42.73 | Jolt | 7.71 |
| q-28c | <code>(["01 Distribuzione" "1.9" "(#1.1)"])</code> | 57.27 / 53.60 / 53.58 | 104.99 / 95.49 / 121.45 | Jolt | 54.88 |
| q-29a | <code>(["Andrews, Julie"])</code> | 142.83 / 55.22 / 55.13 | 370.53 / 472.84 / 418.97 | Jolt | 390.73 |
| q-29b | <code>(["Andrews, Julie"])</code> | 54.62 / 48.40 / 48.39 | 53.08 / 55.83 / 50.55 | Jolt | 4.79 |
| q-29c | <code>(["Lola" "Andrews, Julie" "Hoodwinked!"])</code> | 58.54 / 57.82 / 57.76 | 87.88 / 81.12 / 90.64 | Jolt | 28.09 |
| q-30a | <code>(["Horror" "100356" "Abrams, J.J." "16 Blocks"])</code> | 201.45 / 200.92 / 199.12 | 136.16 / 168.39 / 177.95 | JVM | 26.85 |
| q-30b | <code>(["Horror" "194782" "Shannon, Damian" "Freddy vs. Jason"])</code> | 36.79 / 36.59 / 36.24 | 44.57 / 46.89 / 47.87 | Jolt | 10.97 |
| q-30c | <code>(["Action" "100356" "Abernathy, Lewis" "$"])</code> | 209.52 / 211.77 / 208.33 | 311.03 / 280.19 / 346.80 | Jolt | 103.44 |
| q-31a | <code>(["Horror" "1040" "Agnew, Jim" "2001 Maniacs"])</code> | 187.97 / 185.41 / 180.53 | 151.14 / 200.47 / 139.13 | JVM | 13.16 |
| q-31b | <code>(["Horror" "129755" "Bousman, Darren Lynn" "Saw"])</code> | 32.92 / 35.25 / 34.01 | 26.44 / 37.77 / 29.36 | JVM | 1.06 |
| q-31c | <code>(["Action" "1008" "Abraham, Brad" "11:14"])</code> | 198.10 / 197.40 / 196.52 | 76.09 / 79.57 / 81.93 | JVM | 116.20 |
| q-32a | <code>()</code> | 4.89 / 4.15 / 4.23 | 113.71 / 139.86 / 103.95 | Jolt | 117.71 |
| q-32b | <code>(["alternate language version of" "12 oz. Mouse" "'Angel': Season 2 Overview"])</code> | 17.62 / 17.62 / 16.79 | 12.72 / 12.70 / 15.38 | JVM | 3.17 |
| q-33a | <code>(["495 Productions" "495 Productions" "3.3" "2.7" "A Double Shot at Love" "A Shot at Love with Tila Tequila"])</code> | 37.47 / 28.07 / 27.53 | 110.81 / 130.98 / 107.11 | Jolt | 91.24 |
| q-33b | <code>(["MTV Netherlands" "495 Productions" "3.3" "2.7" "A Double Shot at Love" "A Shot at Love with Tila Tequila"])</code> | 27.03 / 26.69 / 26.09 | 36.57 / 70.72 / 35.49 | Jolt | 26.71 |
| q-33c | <code>(["2BE" "495 Productions" "1.3" "1.0" "A Double Shot at Love" "A Double Shot at Love"])</code> | 37.35 / 37.95 / 37.17 | 44.15 / 39.12 / 40.27 | Jolt | 2.13 |
