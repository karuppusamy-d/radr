# Trip templates

A rider can save a planned trip under a name and plan it again later. A template keeps the destination, the stops in order, a fixed or current start, the vehicle, the ride style and what to avoid. It never keeps the route.

## Using the app

- **Save**: a planned trip in Explore has "Save as template" beside "Reverse the trip". The dialog asks for a name and, when the app knows where the trip starts, whether to always start there. When that switch is off, the trip starts wherever the rider is when they open it. The switch is on by default only for a trip that already has its own start, such as a shared one.
- **Open**: Saved > Trips lists the templates. Tapping one shows its places and options, with "Plan this trip", Rename, Duplicate and Delete.
- **Planning again**: the route is planned as new with the current maps and plan, so it can differ from last time. Like any new plan, it counts as one online request where the plan has a limit.
- **Nothing changes silently**: a template whose ride style is not in the current plan is planned as Balanced, and a message names both styles. Its page marks such a style with "(Pro)" before it is opened. A vehicle or style this version does not know gets its own message.

## Access

| Plan | Create and duplicate | List, open, rename and delete |
| --- | --- | --- |
| Lifetime Offline or subscription | Yes | Yes |
| Free on Play | No, a "Pro" row and button open the plans | Yes, for templates made earlier |
| FOSS | No | Only if a backup brought some back, otherwise templates are not shown |

`ProFeature.TRIP_TEMPLATES` decides access. `TripTemplateStore` checks it itself when it creates or copies a template, so no screen can skip the rule. FOSS always runs on the Free tier and hides locked ride styles, and templates follow that convention.

## Riding lock

While moving on a ride no template opens and nothing about one can be changed. A template page that is already open stays readable. During any ride, also when stopped, "Plan this trip" asks the rider to end the ride first, because planning would replace the route they are on.

## Storage

`TripTemplateStore` writes `trip_templates.json` through `JsonFileStore`, which packing lists use too: a change is on disk before the screen shows it, and a file that cannot be read is renamed to `.corrupt` instead of overwritten. There can be 100 templates with names of up to 60 characters. Vehicle and style are stored by name, so a value from another version is reported when the template is opened and does not lose the file.

Templates stay on the phone and are not part of cloud sync. Android's own backup covers them like saved places and the ride log, when the rider has it switched on.
