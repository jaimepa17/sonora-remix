use gpui::prelude::*;
use gpui::{
    AnyElement, App, Context, Entity, FontWeight, Render, ScrollHandle, SharedString, Window, div,
};
use i18n::t;
use music::{Album, Playlist, SavedArtist, Track, TrackSource as MusicSource};
use router::{Destination, SettingsPage, navigate};
use state::{Hub, Playback, Sonora};
use ui::{
    ActiveTheme as _, Badge, Button, Card, ClippedText, Label, Listing as _, Scrollbar, Steady,
    TabBar, TableDelegate, TableEvent, TableState,
};

use crate::chrome::Chrome;
use crate::shared::album_grid::CardGrid;
use crate::shared::blend::Joined;
use crate::shared::cards;
use crate::shared::hero::{HeroMetaStrip, PageHero};
use crate::shared::marks::ProviderMark;
use crate::shared::page::Page;
use crate::shared::tracks::{HUB_COLUMNS, TrackSource as TableSource, TrackTable as _, Tracks};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum HubTab {
    Home,
    Songs,
    Albums,
    Artists,
    Playlists,
}

struct HubTracks(Entity<Hub>);

impl Tracks for HubTracks {
    fn tracks<'a>(&self, cx: &'a App) -> Joined<'a, Track> {
        Joined::new(self.0.read(cx).tracks(), &[])
    }

    fn is_loading(&self, cx: &App) -> bool {
        self.0.read(cx).is_loading()
    }
}

pub(crate) struct HubView {
    hub: Entity<Hub>,
    playback: Entity<Playback>,
    scrollbar: Entity<Scrollbar>,
    table: Entity<TableState<TableSource>>,
    width: Steady,
    tab: HubTab,
}

impl HubView {
    pub(crate) fn new(
        hub: Entity<Hub>,
        playback: Entity<Playback>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Self {
        let width = Page::table_width(window, cx);
        let id = cx.entity_id();
        let scrollbar = cx.new(|_| Scrollbar::new(ScrollHandle::new()).watching(id));
        let table = cx.new(|cx| {
            let menu = cx.new(|_| Scrollbar::inset().watching(id));
            let source = TableSource::new(
                HUB_COLUMNS,
                HubTracks(hub.clone()),
                playback.clone(),
                menu,
                cx,
            )
            .table(cx.weak_entity());
            TableState::new(TableDelegate::new(source, width, cx), cx).follow(&scrollbar, cx)
        });

        let chrome = Chrome::entity(cx);
        cx.observe(&chrome, |_, _, cx| cx.notify()).detach();
        cx.observe(&hub, |this, _, cx| {
            this.table.rebuild(cx);
            cx.notify();
        })
        .detach();
        cx.observe(&playback, |this, _, cx| {
            this.table.refresh(cx);
            cx.notify();
        })
        .detach();
        cx.subscribe(&table, |this, _, event, cx| match event {
            TableEvent::DoubleClicked(display) => this.table.play(*display, cx),
            TableEvent::Activated(display) => this.table.play_or_toggle(*display, cx),
            TableEvent::Removed => this.table.drop_picked(cx),
            _ => {}
        })
        .detach();

        Self {
            hub,
            playback,
            scrollbar,
            table,
            width: Steady::default(),
            tab: HubTab::Home,
        }
    }

    pub(crate) fn refresh(&mut self, cx: &mut Context<Self>) {
        self.hub.update(cx, |hub, cx| hub.refresh(cx));
    }

    fn set_tab(&mut self, tab: HubTab, cx: &mut Context<Self>) {
        if self.tab == tab {
            return;
        }
        self.tab = tab;
        cx.notify();
    }

    /// Opens the page on `tab`, which the library rows use to show their section of the hub.
    pub(crate) fn select(&mut self, tab: HubTab, cx: &mut Context<Self>) {
        self.set_tab(tab, cx);
    }

    fn header(&self, cx: &App) -> AnyElement {
        let hub = self.hub.read(cx);
        let sections = hub.sections();
        let songs: usize = sections.iter().map(|section| section.tracks.len()).sum();
        let playlists: usize = sections.iter().map(|section| section.playlists.len()).sum();
        let albums: usize = sections.iter().map(|section| section.albums.len()).sum();
        let artists: usize = sections.iter().map(|section| section.artists.len()).sum();
        let mut strip = HeroMetaStrip::new()
            .text(t!("count-songs", count = songs))
            .text(t!("count-albums", count = albums))
            .text(t!("count-artists", count = artists))
            .text(t!("count-playlists", count = playlists));
        if !sections.is_empty() {
            strip = strip.text(t!("hub-sources", count = sections.len()));
        }

        PageHero::new("hub-hero", t!("nav-hub"))
            .fallback("icons/library-big.svg")
            .accent()
            .eyebrow(t!("hub-eyebrow"))
            .meta(strip)
            .into_any_element()
    }

    fn tabs(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let chosen = self.tab;
        TabBar::segmented(
            "hub-tabs",
            [
                (HubTab::Home, t!("nav-home")),
                (HubTab::Songs, t!("nav-songs")),
                (HubTab::Albums, t!("nav-albums")),
                (HubTab::Artists, t!("nav-artists")),
                (HubTab::Playlists, t!("nav-playlists")),
            ],
            chosen,
            cx.listener(|this, tab: &HubTab, _, cx| this.set_tab(*tab, cx)),
        )
        .name(t!("nav-hub"))
        .max_w_full()
    }

    /// Each source's recommendations above its playlists: the provider's quick picks, what it
    /// lists as played lately, and its shelves reduced to the songs and playlists the hub can
    /// play without leaving the page.
    fn recommendations(&self, window: &Window, cx: &Context<Self>) -> AnyElement {
        let hub = self.hub.read(cx);
        let layout = CardGrid::layout(self.width.get(), window);
        let theme = *cx.theme();

        if hub.is_loading() && hub.sections().is_empty() {
            return div()
                .flex()
                .flex_wrap()
                .w_full()
                .gap_x(layout.gap)
                .gap_y_6()
                .children((0..6usize).map(|place| {
                    Card::skeleton(("hub-pending", place))
                        .tile(layout.card)
                        .into_any_element()
                }))
                .into_any_element();
        }
        if hub.sections().is_empty() {
            return Label::new(t!("hub-no-sources"))
                .vacant()
                .status("hub-no-sources")
                .into_any_element();
        }

        let mut page = div().flex().flex_col().gap_8();
        for (index, section) in hub.sections().iter().enumerate() {
            let mark = match section.source.is_local() {
                true => crate::shared::blend::LOCAL_MARK,
                false => {
                    ProviderMark::of(section.source.provider_slug().unwrap_or_default()).logo()
                }
            };
            let heading = div()
                .flex()
                .items_center()
                .gap_2()
                .child(Badge::icon(mark))
                .child(
                    Label::new(SharedString::from(section.name.clone()))
                        .title()
                        .heading(("hub-source", index), 2),
                );

            let mut shelves = div().flex().flex_col().gap_6();
            for (shelf_index, shelf) in section.shelves.iter().enumerate() {
                let total = shelf.tracks.len() + shelf.playlists.len();
                let tracks = shelf.tracks.iter().enumerate().map(|(place, track)| {
                    source_track_card(
                        (
                            "hub-recommendation",
                            index * 100_000 + shelf_index * 1_000 + place,
                        ),
                        track,
                        &section.source,
                        &section.name,
                        &self.playback,
                        cx,
                    )
                    .tile(layout.card)
                    .flat()
                    .aria_position_in_set(place + 1)
                    .aria_size_of_set(total)
                    .into_any_element()
                });
                let playlists = shelf.playlists.iter().enumerate().map(|(place, playlist)| {
                    let place = shelf.tracks.len() + place;
                    let card = match section.source.is_local() {
                        true => cards::playlist_card(
                            (
                                "hub-recommendation",
                                index * 100_000 + shelf_index * 1_000 + place,
                            ),
                            playlist,
                            &self.playback,
                            cx,
                        ),
                        false => source_playlist_card(
                            (
                                "hub-recommendation",
                                index * 100_000 + shelf_index * 1_000 + place,
                            ),
                            playlist,
                            &section.source,
                            &section.name,
                            self.hub.clone(),
                        ),
                    };
                    card.tile(layout.card)
                        .flat()
                        .aria_position_in_set(place + 1)
                        .aria_size_of_set(total)
                        .into_any_element()
                });

                shelves = shelves.child(
                    div()
                        .flex()
                        .flex_col()
                        .gap_3()
                        .child(
                            Label::new(i18n::translate(&shelf.title))
                                .heading(("hub-shelf", index * 100 + shelf_index), 3),
                        )
                        .child(
                            div()
                                .flex()
                                .flex_wrap()
                                .w_full()
                                .gap_x(layout.gap)
                                .gap_y_6()
                                .children(tracks.chain(playlists)),
                        ),
                );
            }

            page = page.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_4()
                    .child(heading)
                    .when(section.source.is_local(), |this| {
                        this.child(local_controls(index, cx))
                    })
                    .when(section.shelves.is_empty() && hub.is_loading(), |this| {
                        this.child(
                            div()
                                .flex()
                                .flex_wrap()
                                .w_full()
                                .gap_x(layout.gap)
                                .gap_y_6()
                                .children((0..3usize).map(|place| {
                                    Card::skeleton(("hub-home-pending", index * 10 + place))
                                        .tile(layout.card)
                                        .into_any_element()
                                })),
                        )
                    })
                    .when(section.shelves.is_empty() && !hub.is_loading(), |this| {
                        this.child(
                            Label::new(t!("hub-no-recommendations"))
                                .vacant()
                                .status(("hub-no-recommendations", index)),
                        )
                    })
                    .child(shelves)
                    .child(div().h(theme.metrics.inset)),
            );
        }
        page.into_any_element()
    }

    /// The albums of every source, by card, played through the account that lists them.
    fn albums(&self, window: &Window, cx: &Context<Self>) -> AnyElement {
        let hub = self.hub.read(cx);
        let layout = CardGrid::layout(self.width.get(), window);
        let theme = *cx.theme();

        if hub.is_loading() && hub.sections().is_empty() {
            return div()
                .flex()
                .flex_wrap()
                .w_full()
                .gap_x(layout.gap)
                .gap_y_6()
                .children((0..6usize).map(|place| {
                    Card::skeleton(("hub-pending", place))
                        .tile(layout.card)
                        .into_any_element()
                }))
                .into_any_element();
        }
        if hub.sections().is_empty() {
            return Label::new(t!("hub-no-sources"))
                .vacant()
                .status("hub-no-sources")
                .into_any_element();
        }

        let mut page = div().flex().flex_col().gap_8();
        for (index, section) in hub.sections().iter().enumerate() {
            let count = section.albums.len();
            let cards = section.albums.iter().enumerate().map(|(place, album)| {
                let card = match section.source.is_local() {
                    true => cards::album_card(
                        ("hub-album", index * 10_000 + place),
                        album,
                        &self.playback,
                        cx,
                    ),
                    false => source_album_card(
                        ("hub-album", index * 10_000 + place),
                        album,
                        &section.source,
                        &section.name,
                        self.hub.clone(),
                    ),
                };
                card.tile(layout.card)
                    .flat()
                    .aria_position_in_set(place + 1)
                    .aria_size_of_set(count)
                    .into_any_element()
            });
            let mark = match section.source.is_local() {
                true => crate::shared::blend::LOCAL_MARK,
                false => {
                    ProviderMark::of(section.source.provider_slug().unwrap_or_default()).logo()
                }
            };
            let heading = div()
                .flex()
                .items_center()
                .gap_2()
                .child(Badge::icon(mark))
                .child(
                    Label::new(SharedString::from(section.name.clone()))
                        .title()
                        .heading(("hub-source", index), 2),
                );

            page = page.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_4()
                    .child(heading)
                    .when_some(section.albums_error.clone(), |this, _| {
                        this.child(source_failed(index))
                    })
                    .when(count == 0 && section.albums_error.is_none(), |this| {
                        this.child(
                            Label::new(t!("hub-no-albums"))
                                .vacant()
                                .status(("hub-no-albums", index)),
                        )
                    })
                    .when(count > 0, |this| {
                        this.child(
                            div()
                                .flex()
                                .flex_wrap()
                                .w_full()
                                .gap_x(layout.gap)
                                .gap_y_6()
                                .children(cards),
                        )
                    })
                    .child(div().h(theme.metrics.inset)),
            );
        }
        page.into_any_element()
    }

    /// The artists of every source, by card, played through the account that lists them.
    fn artists(&self, window: &Window, cx: &Context<Self>) -> AnyElement {
        let hub = self.hub.read(cx);
        let layout = CardGrid::layout(self.width.get(), window);
        let theme = *cx.theme();

        if hub.is_loading() && hub.sections().is_empty() {
            return div()
                .flex()
                .flex_wrap()
                .w_full()
                .gap_x(layout.gap)
                .gap_y_6()
                .children((0..6usize).map(|place| {
                    Card::skeleton(("hub-pending", place))
                        .tile(layout.card)
                        .into_any_element()
                }))
                .into_any_element();
        }
        if hub.sections().is_empty() {
            return Label::new(t!("hub-no-sources"))
                .vacant()
                .status("hub-no-sources")
                .into_any_element();
        }

        let mut page = div().flex().flex_col().gap_8();
        for (index, section) in hub.sections().iter().enumerate() {
            let count = section.artists.len();
            let cards = section.artists.iter().enumerate().map(|(place, artist)| {
                let card = match section.source.is_local() {
                    true => cards::artist_card(
                        ("hub-artist", index * 10_000 + place),
                        artist,
                        &self.playback,
                        cx,
                    ),
                    false => source_artist_card(
                        ("hub-artist", index * 10_000 + place),
                        artist,
                        &section.source,
                        &section.name,
                        self.hub.clone(),
                    ),
                };
                card.tile(layout.card)
                    .flat()
                    .aria_position_in_set(place + 1)
                    .aria_size_of_set(count)
                    .into_any_element()
            });
            let mark = match section.source.is_local() {
                true => crate::shared::blend::LOCAL_MARK,
                false => {
                    ProviderMark::of(section.source.provider_slug().unwrap_or_default()).logo()
                }
            };
            let heading = div()
                .flex()
                .items_center()
                .gap_2()
                .child(Badge::icon(mark))
                .child(
                    Label::new(SharedString::from(section.name.clone()))
                        .title()
                        .heading(("hub-source", index), 2),
                );

            page = page.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_4()
                    .child(heading)
                    .when_some(section.artists_error.clone(), |this, _| {
                        this.child(source_failed(index))
                    })
                    .when(count == 0 && section.artists_error.is_none(), |this| {
                        this.child(
                            Label::new(t!("hub-no-artists"))
                                .vacant()
                                .status(("hub-no-artists", index)),
                        )
                    })
                    .when(count > 0, |this| {
                        this.child(
                            div()
                                .flex()
                                .flex_wrap()
                                .w_full()
                                .gap_x(layout.gap)
                                .gap_y_6()
                                .children(cards),
                        )
                    })
                    .child(div().h(theme.metrics.inset)),
            );
        }
        page.into_any_element()
    }

    fn playlists(&self, window: &Window, cx: &Context<Self>) -> AnyElement {
        let hub = self.hub.read(cx);
        let layout = CardGrid::layout(self.width.get(), window);
        let theme = *cx.theme();

        if hub.is_loading() && hub.sections().is_empty() {
            return div()
                .flex()
                .flex_wrap()
                .w_full()
                .gap_x(layout.gap)
                .gap_y_6()
                .children((0..6usize).map(|place| {
                    Card::skeleton(("hub-pending", place))
                        .tile(layout.card)
                        .into_any_element()
                }))
                .into_any_element();
        }
        if hub.sections().is_empty() {
            return Label::new(t!("hub-no-sources"))
                .vacant()
                .status("hub-no-sources")
                .into_any_element();
        }

        let mut page = div().flex().flex_col().gap_8();
        for (index, section) in hub.sections().iter().enumerate() {
            let count = section.playlists.len();
            let cards = section
                .playlists
                .iter()
                .enumerate()
                .map(|(place, playlist)| {
                    let card = match section.source.is_local() {
                        true => cards::playlist_card(
                            ("hub-playlist", index * 10_000 + place),
                            playlist,
                            &self.playback,
                            cx,
                        ),
                        false => source_playlist_card(
                            ("hub-playlist", index * 10_000 + place),
                            playlist,
                            &section.source,
                            &section.name,
                            self.hub.clone(),
                        ),
                    };
                    card.tile(layout.card)
                        .flat()
                        .aria_position_in_set(place + 1)
                        .aria_size_of_set(count)
                        .into_any_element()
                });

            let mark = match section.source.is_local() {
                true => "icons/file-music.svg",
                false => {
                    ProviderMark::of(section.source.provider_slug().unwrap_or_default()).logo()
                }
            };
            let heading = div()
                .flex()
                .items_center()
                .gap_2()
                .child(Badge::icon(mark))
                .child(
                    Label::new(SharedString::from(section.name.clone()))
                        .title()
                        .heading(("hub-source", index), 2),
                );
            page = page.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_4()
                    .child(heading)
                    .when(section.source.is_local(), |this| {
                        this.child(local_controls(index, cx))
                    })
                    .when_some(section.error.clone(), |this, _| {
                        this.child(source_failed(index))
                    })
                    .when(count == 0 && section.error.is_none(), |this| {
                        this.child(
                            Label::new(t!("hub-no-playlists"))
                                .vacant()
                                .status(("hub-no-playlists", index)),
                        )
                    })
                    .when(count > 0, |this| {
                        this.child(
                            div()
                                .flex()
                                .flex_wrap()
                                .w_full()
                                .gap_x(layout.gap)
                                .gap_y_6()
                                .children(cards),
                        )
                    })
                    .child(div().h(theme.metrics.inset)),
            );
        }
        page.into_any_element()
    }
}

/// A playlist of a source other than the local store. Pressing it, or its play control, asks
/// the hub to fetch it through that source and start it here.
fn source_playlist_card(
    id: impl Into<gpui::ElementId>,
    playlist: &Playlist,
    source: &MusicSource,
    provider: &str,
    hub: Entity<Hub>,
) -> Card {
    let mark = ProviderMark::of(source.provider_slug().unwrap_or_default());
    let name = playlist.name.clone();
    let owner = playlist.owner.clone();
    let cover = playlist.cover.clone();
    let press_playlist = playlist.clone();
    let play_playlist = playlist.clone();
    let press_source = source.clone();
    let play_source = source.clone();
    let opened = hub.clone();
    let played = hub;
    let provider = SharedString::from(provider.to_owned());

    Card::new(id, SharedString::from(name))
        .aria_description(provider.clone())
        .cover(cover)
        .weight(FontWeight::SEMIBOLD)
        .underline()
        .meta(ClippedText::new("meta", owner))
        .mark(mark.logo(), provider)
        .hint()
        .press(move |_, _, cx| {
            opened.update(cx, |hub, cx| {
                hub.play_playlist(press_playlist.clone(), press_source.clone(), cx)
            });
        })
        .play(false, move |_, _, cx| {
            played.update(cx, |hub, cx| {
                hub.play_playlist(play_playlist.clone(), play_source.clone(), cx)
            });
        })
}

/// The row that lets the listener curate what the music folder scans, shown under the Local
/// Files heading in both tabs: add a folder, add loose files, or open the full list.
fn local_controls(index: usize, cx: &App) -> AnyElement {
    let theme = *cx.theme();
    let configured = !Sonora::global(cx).session.read(cx).local_paths().is_empty();

    div()
        .flex()
        .items_center()
        .gap_2()
        .flex_wrap()
        .when(!configured, |this| {
            this.child(
                Label::new(t!("library-local-unconfigured")).text_color(theme.muted_foreground),
            )
        })
        .child(
            crate::shared::local::choose_button(("hub-local-folder", index))
                .outline()
                .small(),
        )
        .child(
            crate::shared::local::files_button(("hub-local-file", index))
                .outline()
                .small(),
        )
        .child(
            Button::new(("hub-local-manage", index))
                .ghost()
                .small()
                .icon("icons/settings.svg")
                .label(t!("settings-music-folders"))
                .on_click(|_, _, cx| {
                    navigate(Destination::Settings(SettingsPage::MusicFolders), cx)
                }),
        )
        .into_any_element()
}

/// An album of a source other than the local store. Pressing it, or its play control, asks the
/// hub to fetch it through that source and start it here.
fn source_album_card(
    id: impl Into<gpui::ElementId>,
    album: &Album,
    source: &MusicSource,
    provider: &str,
    hub: Entity<Hub>,
) -> Card {
    let mark = ProviderMark::of(source.provider_slug().unwrap_or_default());
    let name = album.name.clone();
    let artists = album.artists.clone();
    let cover = album.cover_large.clone().or_else(|| album.cover.clone());
    let press_album = album.clone();
    let play_album = album.clone();
    let press_source = source.clone();
    let play_source = source.clone();
    let opened = hub.clone();
    let played = hub;
    let provider = SharedString::from(provider.to_owned());

    Card::new(id, SharedString::from(name))
        .aria_description(SharedString::from(artists.clone()))
        .cover(cover)
        .fallback("icons/disc-3.svg")
        .weight(FontWeight::SEMIBOLD)
        .underline()
        .meta(ClippedText::new("meta", SharedString::from(artists)))
        .mark(mark.logo(), provider)
        .hint()
        .press(move |_, _, cx| {
            opened.update(cx, |hub, cx| {
                hub.play_album(press_album.clone(), press_source.clone(), cx)
            });
        })
        .play(false, move |_, _, cx| {
            played.update(cx, |hub, cx| {
                hub.play_album(play_album.clone(), play_source.clone(), cx)
            });
        })
}

/// An artist of a source other than the local store, played through the account that lists
/// them since their page is not wired to the source yet.
fn source_artist_card(
    id: impl Into<gpui::ElementId>,
    artist: &SavedArtist,
    source: &MusicSource,
    provider: &str,
    hub: Entity<Hub>,
) -> Card {
    let mark = ProviderMark::of(source.provider_slug().unwrap_or_default());
    let name = artist.name.clone();
    let cover = artist.cover.clone();
    let press_artist = artist.clone();
    let play_artist = artist.clone();
    let press_source = source.clone();
    let play_source = source.clone();
    let opened = hub.clone();
    let played = hub;
    let provider = SharedString::from(provider.to_owned());

    Card::new(id, SharedString::from(name))
        .aria_description(t!("kind-artist"))
        .cover(cover)
        .fallback(ui::PinKind::Artist.icon())
        .circle()
        .weight(FontWeight::SEMIBOLD)
        .underline()
        .meta(ClippedText::new("meta", t!("kind-artist")))
        .mark(mark.logo(), provider)
        .hint()
        .press(move |_, _, cx| {
            opened.update(cx, |hub, cx| {
                hub.play_artist(press_artist.clone(), press_source.clone(), cx)
            });
        })
        .play(false, move |_, _, cx| {
            played.update(cx, |hub, cx| {
                hub.play_artist(play_artist.clone(), play_source.clone(), cx)
            });
        })
}

/// A source whose library could not be read: what happened, and the way to its accounts so an
/// expired sign-in can be renewed without leaving the hub.
fn source_failed(index: usize) -> AnyElement {
    div()
        .flex()
        .items_center()
        .gap_2()
        .flex_wrap()
        .child(
            Label::new(t!("hub-source-failed"))
                .vacant()
                .status(("hub-source-failed", index)),
        )
        .child(
            Button::new(("hub-source-accounts", index))
                .ghost()
                .small()
                .icon("icons/user-round.svg")
                .label(t!("account-manage"))
                .on_click(|_, _, cx| navigate(Destination::Settings(SettingsPage::Accounts), cx)),
        )
        .into_any_element()
}

/// A recommended song of a source. Pressing it plays it through the account that listed it,
/// and its play control toggles the song while it is the one on air.
fn source_track_card(
    id: impl Into<gpui::ElementId>,
    track: &Track,
    source: &MusicSource,
    provider: &str,
    playback: &Entity<Playback>,
    cx: &App,
) -> Card {
    let mark = match source.is_local() {
        true => crate::shared::blend::LOCAL_MARK,
        false => ProviderMark::of(source.provider_slug().unwrap_or_default()).logo(),
    };
    let (current, playing) = cards::track_status(track, playback, cx);
    let toggled = playback.clone();
    let started = playback.clone();
    let resumed = track.clone();
    let pressed = playback.clone();
    let restarted = track.clone();

    cards::track_card(id, track, playback, cx)
        .mark(mark, SharedString::from(provider.to_owned()))
        .meta(ClippedText::new("meta", track.artists.clone()))
        .play(playing, move |_, _, cx| match current {
            true => toggled.update(cx, |playback, cx| playback.toggle_play(cx)),
            false => started.update(cx, |playback, cx| playback.play(&resumed, cx)),
        })
        .press(move |_, _, cx| pressed.update(cx, |playback, cx| playback.play(&restarted, cx)))
}

impl Render for HubView {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let pad = cx.theme().metrics.inset;
        let room = Page::content_width(window, pad * 2., cx);
        self.width.follow(room);

        let header = div()
            .px(pad)
            .flex()
            .flex_col()
            .gap_4()
            .child(self.header(cx))
            .child(div().flex().child(self.tabs(cx)));
        let page = Page::new("hub-page", &self.scrollbar)
            .pt(pad)
            .pb(pad)
            .child(header);

        match self.tab {
            HubTab::Home => div()
                .size_full()
                .child(
                    page.child(
                        div()
                            .px(pad)
                            .pt(pad)
                            .child(self.recommendations(window, cx)),
                    ),
                )
                .into_any_element(),
            HubTab::Songs => div()
                .size_full()
                .child(page.table(&self.table))
                .into_any_element(),
            HubTab::Albums => div()
                .size_full()
                .child(page.child(div().px(pad).pt(pad).child(self.albums(window, cx))))
                .into_any_element(),
            HubTab::Artists => div()
                .size_full()
                .child(page.child(div().px(pad).pt(pad).child(self.artists(window, cx))))
                .into_any_element(),
            HubTab::Playlists => div()
                .size_full()
                .child(page.child(div().px(pad).pt(pad).child(self.playlists(window, cx))))
                .into_any_element(),
        }
    }
}
